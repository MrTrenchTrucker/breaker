package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.tokens.MutableClock
import dev.breaker.server.syncapi.tokens.TokenFixtures
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The public module must install GET /v1/admin/users through syncApiModule itself. Every
 * route-direct test installs the route alone, so deleting the registration call in
 * SyncApiApplication leaves them green; this one goes through the real module and fails
 * when the wiring is gone (all three calls answer 404 instead of 401/403/200).
 */
internal class AdminListUsersWiringTest : TempDatabaseTest() {

    @Test
    fun `the application module installs GET admin users behind the admin gate`() {
        val temp = openTemp()
        val tokens = TokenFixtures.tokenStore(temp, MutableClock(TokenFixtures.START))
        val admin = TokenFixtures.register(temp, "adminw", 1)   // the first registered account is the admin
        val user = TokenFixtures.register(temp, "userrw", 2)    // a plain user
        val adminAuth = "Bearer " + TokenFixtures.issuedOf(runBlocking { tokens.issueSession(admin.accountId) }).secret.reveal()
        val userAuth = "Bearer " + TokenFixtures.issuedOf(runBlocking { tokens.issueSession(user.accountId) }).secret.reveal()
        val seen = ArrayList<String>()
        runBlocking<Unit> {
            testApplication {
                application {
                    syncApiModule(
                        AccountFixtures.newStore(temp),
                        tokens,
                        dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.newStore(temp),
                        HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                    )
                }
                val noToken = client.get("/v1/admin/users")
                seen.add(noToken.status.value.toString())
                val nonAdmin = client.get("/v1/admin/users") { header("Authorization", userAuth) }
                seen.add(nonAdmin.status.value.toString())
                val adminRes = client.get("/v1/admin/users") { header("Authorization", adminAuth) }
                seen.add(adminRes.status.value.toString() + " " + adminRes.bodyAsText())
            }
        }
        assertEquals("sync-api: GET /v1/admin/users with no token through the module", "401", seen[0])
        assertEquals("sync-api: GET /v1/admin/users for a plain user through the module", "403", seen[1])
        assertEquals(
            "sync-api: GET /v1/admin/users for an admin through the module (username+role only)",
            """200 {"users":[{"username":"adminw","role":"admin"},{"username":"userrw","role":"user"}],"truncated":false}""",
            seen[2],
        )
    }
}
