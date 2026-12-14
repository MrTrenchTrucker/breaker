package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import dev.breaker.server.syncapi.transcriptions.syncRoutes
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Which routes fail CLOSED when the counter store cannot be read or written (ADR-041 Update "fail closed"):
// register, login and complete-reset answer the fixed 503 and do nothing else; salt, the sync push and the older-rows
// read are open, so they go on and count nothing. The counter store here runs on a second, closed database, so only the
// limit store is down: the account, token and transcription stores still work, and an open route answers as it does normally.
internal class RateLimitStoreDownTest : ResetRouteTestBase() {

    private lateinit var downDb: TempDatabase
    private lateinit var downCounters: RateLimitCounterStore
    private val unavailableBody = """{"error":"unavailable","message":"The service is unavailable, try again later"}"""

    @Before
    fun closeTheCounterStore() {
        downDb = TestDatabases.openTemp()
        downCounters = RateLimitCounterStore(downDb.db, AccountFixtures.fixedClock)
        downDb.closeKeepingFiles()
    }

    @After
    fun dropTheCounterStore() {
        downDb.close()
    }

    private fun withRoutes(block: suspend ApplicationTestBuilder.() -> Unit) {
        runBlocking {
            testApplication {
                application {
                    routing {
                        authRegisterRoute(accountStore, downCounters)
                        authSaltRoute(accountStore, downCounters)
                    }
                    authLoginRoute(accountStore, tokenStore, downCounters)
                    authCompleteResetRoute(accountStore, tokenStore, downCounters)
                    syncRoutes(tokenStore, transcriptionStore, downCounters, accountStore.settings)
                }
                block()
            }
        }
    }

    private suspend fun ApplicationTestBuilder.postJson(path: String, body: String, bearer: String? = null): HttpResponse =
        client.post(path) {
            contentType(ContentType.Application.Json)
            setBody(body)
            if (bearer != null) header(HttpHeaders.Authorization, "Bearer $bearer")
        }

    private suspend fun assertUnavailable(claim: String, reply: HttpResponse) {
        assertEquals("sync-api: $claim status", HttpStatusCode.ServiceUnavailable, reply.status)
        assertEquals("sync-api: $claim body", unavailableBody, reply.bodyAsText())
        assertTrue("sync-api: $claim has no Retry-After", reply.headers["Retry-After"].isNullOrBlank())
    }

    private fun loginBody(name: String, seed: Int): String =
        """{"username":"$name","auth_verifier":"${Base64.getEncoder().encodeToString(AccountFixtures.verifierBytes(seed))}"}"""

    // One of the three routes that fail closed: with the limit store down it answers the fixed 503 and creates nothing.
    @Test
    fun `register answers 503 and creates no account when the limit store is down`() {
        val before = AccountFixtures.accountCount(temp)
        withRoutes {
            val body = """{"username":"newdriver","salt":"${Base64.getEncoder().encodeToString(AccountFixtures.salt(9))}",""" +
                """"kdf_params":{"memory_kib":65536,"iterations":3,"parallelism":1},"kdf_version":1,""" +
                """"auth_verifier":"${Base64.getEncoder().encodeToString(AccountFixtures.verifierBytes(9))}"}"""
            assertUnavailable("register", postJson("/v1/auth/register", body))
        }
        assertEquals("sync-api: no account was made", before, AccountFixtures.accountCount(temp))
    }

    // The salt route is open: with the limit store down it goes on and answers the salt that Bob registered with.
    @Test
    fun `salt goes on when the limit store is down`() {
        register("Bob", 3)
        withRoutes {
            val reply = postJson("/v1/auth/salt", nameBody("Bob"))
            assertEquals("sync-api: salt status", HttpStatusCode.OK, reply.status)
            val salt = Base64.getEncoder().encodeToString(AccountFixtures.salt(3))
            assertTrue("sync-api: salt answer for Bob", reply.bodyAsText().contains("\"salt\":\"$salt\""))
        }
    }

    // One of the three routes that fail closed: with the limit store down it answers the fixed 503 and issues no session.
    @Test
    fun `login answers 503 and issues no session when the limit store is down`() {
        register("Bob", 3)
        withRoutes { assertUnavailable("login", postJson("/v1/auth/login", loginBody("Bob", 3))) }
    }

    // One of the three routes that fail closed: with the limit store down it answers the fixed 503.
    @Test
    fun `a wrong reset code answers 503 when the limit store is down`() {
        val adminText = startAdmin()
        pendingAccount(adminText, "Alice", 2)
        withRoutes { assertUnavailable("complete-reset", postJson(completePath, completeBody("Alice", "A".repeat(43)))) }
    }

    // The sync push is open: with the limit store down the push goes on, and the row is stored and listed.
    @Test
    fun `a sync push goes on and is stored when the limit store is down`() {
        val token = sessionToken(register("Bob", 3))
        withRoutes {
            val body = SyncRouteTestSupport.pushBody(SyncRouteTestSupport.CLIENT_ID, "0", SyncRouteTestSupport.ENCRYPTED)
            assertEquals("sync-api: sync push status", HttpStatusCode.NoContent, postJson("/v1/sync", body, token).status)
            val pull = client.get("/v1/transcriptions") { header(HttpHeaders.Authorization, "Bearer $token") }
            assertTrue("sync-api: the push is stored", pull.bodyAsText().contains(SyncRouteTestSupport.CLIENT_ID))
        }
    }

    // The older-rows read is open: with the limit store down the read goes on and is answered.
    @Test
    fun `the older-rows read goes on when the limit store is down`() {
        val token = sessionToken(register("Bob", 3))
        withRoutes {
            val reply = client.get("/v1/transcriptions/older?older_than=1") { header(HttpHeaders.Authorization, "Bearer $token") }
            assertEquals("sync-api: older status", HttpStatusCode.OK, reply.status)
        }
    }

    @Test
    fun `with the switch off the routes go on although the limit store is down`() {
        register("Bob", 3)
        runBlocking { accountStore.settings.setRateLimitsEnabled(false) }
        withRoutes {
            assertEquals("sync-api: login goes on", HttpStatusCode.OK, postJson("/v1/auth/login", loginBody("Bob", 3)).status)
            assertTrue("sync-api: salt goes on", postJson("/v1/auth/salt", nameBody("Bob")).status != HttpStatusCode.ServiceUnavailable)
        }
    }
}
