package dev.breaker.server.syncapi.transcriptions

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.auth.KeyPatterns
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.syncApiModule
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The whole path the phone takes from plaintext rows (key_version 0) to sealed rows (key_version 1), through the real
// application module: a v0 row is stored, the keys upload raises the account to key_version 1, a v1 push of the same
// client_id replaces the row, a new v0 row is refused lower, a v2 row is refused above the account, and the pull
// answers the sealed row at key_version 1.
internal class SealedRowsFlowTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var accounts: AccountStore
    private lateinit var tokens: TokenStore
    private lateinit var token: String

    // A canonical frame of 28 decoded bytes, the floor of a push at key_version 1 and above.
    private val sealed = Base64.getEncoder().encodeToString(ByteArray(28) { it.toByte() })

    @Before
    fun setUp() {
        temp = openTemp()
        accounts = AccountFixtures.newStore(temp)
        tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val registered = runBlocking {
            accounts.register("driver", AccountFixtures.salt(1), AccountFixtures.validKdf, 1, AccountFixtures.verifier(1))
        }
        token = SyncRouteTestSupport.sessionToken(tokens, AccountFixtures.registered(registered).accountId)
    }

    private suspend fun ApplicationTestBuilder.postJson(path: String, body: String): HttpResponse =
        client.post(path) {
            contentType(ContentType.Application.Json)
            header("Authorization", "Bearer $token")
            setBody(body)
        }

    private suspend fun ApplicationTestBuilder.push(clientId: String, keyVersion: Int, encrypted: String): HttpResponse =
        postJson("/v1/sync", SyncRouteTestSupport.pushBody(clientId, keyVersion.toString(), encrypted))

    // The one item of the pull page that names [clientId]: from its client_id member to the end of its object.
    private fun itemOf(page: String, clientId: String): String {
        val start = page.indexOf(""""client_id":"$clientId"""")
        assertTrue("sync-api: $clientId is in the pull: $page", start >= 0)
        return page.substring(start, page.indexOf('}', start))
    }

    @Test
    fun `plaintext rows become sealed rows after the keys upload`() {
        runBlocking {
            testApplication {
                application {
                    syncApiModule(
                        accounts,
                        tokens,
                        SyncRouteTestSupport.newStore(temp),
                        HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                    )
                }
                val first = push(SyncRouteTestSupport.CLIENT_ID, 0, SyncRouteTestSupport.ENCRYPTED)
                assertTrue("sync-api: a v0 row is stored before the keys (${first.status})", first.status.isSuccess())

                val above = push(SyncRouteTestSupport.OTHER_CLIENT_ID, 1, sealed)
                assertEquals("sync-api: v1 before the keys is above the account", HttpStatusCode.Conflict, above.status)
                assertEquals("sync-api: the above body", SyncRouteTestSupport.ABOVE_ACCOUNT_BODY, above.bodyAsText())

                val keys = postJson(
                    "/v1/auth/keys",
                    """{"wrapped_dek":"${KeyPatterns.text(KeyPatterns.wrappedDek())}",""" +
                        """"wrapped_box_privkey":"${KeyPatterns.text(KeyPatterns.wrappedBoxPrivkey())}",""" +
                        """"box_pubkey":"${KeyPatterns.text(KeyPatterns.boxPubkey())}"}""",
                )
                assertEquals("sync-api: the keys upload", HttpStatusCode.OK, keys.status)
                assertEquals("sync-api: the account is at key_version 1", """{"key_version":1}""", keys.bodyAsText())

                val replaced = push(SyncRouteTestSupport.CLIENT_ID, 1, sealed)
                assertTrue("sync-api: the v1 push replaces the v0 row (${replaced.status})", replaced.status.isSuccess())

                val lower = push(SyncRouteTestSupport.OTHER_CLIENT_ID, 0, SyncRouteTestSupport.OTHER_ENCRYPTED)
                assertEquals("sync-api: a new v0 row after the keys is refused", HttpStatusCode.Conflict, lower.status)
                assertEquals("sync-api: the lower body", SyncRouteTestSupport.LOWER_REFUSED_BODY, lower.bodyAsText())

                val ahead = push(SyncRouteTestSupport.OTHER_CLIENT_ID, 2, sealed)
                assertEquals("sync-api: a v2 row is above the account", HttpStatusCode.Conflict, ahead.status)
                assertEquals("sync-api: the above body", SyncRouteTestSupport.ABOVE_ACCOUNT_BODY, ahead.bodyAsText())

                val fresh = push(SyncRouteTestSupport.OTHER_CLIENT_ID, 1, sealed)
                assertTrue("sync-api: a new v1 row is stored (${fresh.status})", fresh.status.isSuccess())

                val pull = client.get("/v1/transcriptions") { header("Authorization", "Bearer $token") }
                assertEquals("sync-api: the pull", HttpStatusCode.OK, pull.status)
                val page = pull.bodyAsText()
                for (clientId in listOf(SyncRouteTestSupport.CLIENT_ID, SyncRouteTestSupport.OTHER_CLIENT_ID)) {
                    val item = itemOf(page, clientId)
                    assertTrue("sync-api: $clientId is at key_version 1 in the pull: $item", item.contains(""""key_version":1,"""))
                    assertTrue("sync-api: $clientId carries the sealed body in the pull: $item", item.contains(""""encrypted":"$sealed""""))
                    assertTrue("sync-api: $clientId is live in the pull: $item", item.contains(""""deleted":false"""))
                }
                assertFalse("sync-api: no plaintext body is left: $page", page.contains(SyncRouteTestSupport.ENCRYPTED))
                assertFalse("sync-api: the refused v0 body never landed: $page", page.contains(SyncRouteTestSupport.OTHER_ENCRYPTED))
            }
        }
    }
}
