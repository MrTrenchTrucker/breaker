package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

// The public module must install the admin unlock route: through syncApiModule itself, a call with no token
// answers the fixed 401 (never 404, which is what an unrouted path answers), and an admin session unlocks
// an account with 204. The route tests install the route by hand, so only this test sees a missing wiring line.
internal class AdminUnlockWiringTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase

    @Before
    fun setUp() {
        temp = openTemp()
    }

    private fun post(authorization: String?, body: String): Pair<HttpStatusCode, String> {
        var answer: Pair<HttpStatusCode, String>? = null
        val tokens = TokenFixtures.tokenStore(temp, MutableClock(TokenFixtures.START))
        runBlocking<Unit> {
            testApplication {
                application {
                    syncApiModule(
                        AccountFixtures.newStore(temp),
                        tokens,
                        SyncRouteTestSupport.newStore(temp),
                        HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                    )
                }
                val response = client.post("/v1/admin/unlock-account") {
                    if (authorization != null) header(HttpHeaders.Authorization, "Bearer $authorization")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                answer = Pair(response.status, response.bodyAsText())
            }
        }
        return checkNotNull(answer)
    }

    @Test
    fun `the public module answers 401 and not 404 for an unlock call with no token`() {
        val answer = post(null, """{"username":"alice"}""")
        assertEquals("sync-api: the unlock route is installed (a missing route answers 404)", HttpStatusCode.Unauthorized, answer.first)
        assertEquals(
            "sync-api: the fixed 401 body",
            """{"error":"unauthorized","message":"Invalid or missing token"}""",
            answer.second,
        )
    }

    @Test
    fun `the public module lets an admin session unlock an account with 204`() {
        val admin = TokenFixtures.register(temp, "root", 1)
        TokenFixtures.register(temp, "alice", 2)
        val tokens = TokenFixtures.tokenStore(temp, MutableClock(TokenFixtures.START))
        val adminText = SyncRouteTestSupport.sessionToken(tokens, admin.accountId)
        val answer = post(adminText, """{"username":"alice"}""")
        assertEquals("sync-api: an admin unlock through the real module", HttpStatusCode.NoContent, answer.first)
        assertEquals("sync-api: the 204 has no body", "", answer.second)
    }
}
