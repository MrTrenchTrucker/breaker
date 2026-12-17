package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.VerifyResult
import dev.breaker.server.syncapi.auth.Reply
import dev.breaker.server.syncapi.auth.ResetRouteTestBase
import dev.breaker.server.syncapi.auth.tokenStateOf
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [adminUnlockAccountRoute] — `POST /v1/admin/unlock-account`.
 *
 * Admin only (a session, or an agent token with the admin scope). The route deletes every
 * wrong-password row of one account name and touches no token, password, key or session.
 * The checks run in this order: the caller, the admin role, the body size, the body shape,
 * then the name. A name that is invalid or unknown is one fixed 404.
 */
internal class AdminUnlockAccountRouteTest : ResetRouteTestBase() {

    private val unlockPath = "/v1/admin/unlock-account"
    private val addressA = "10.0.0.1"
    private val addressB = "10.0.0.2"

    private fun postUnlock(bearer: String?, body: String): Reply {
        var reply: Reply? = null
        runBlocking {
            testApplication {
                application { adminUnlockAccountRoute(tokenStore, accountStore) }
                val response = client.post(unlockPath) {
                    if (bearer != null) header(HttpHeaders.Authorization, "Bearer $bearer")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                reply = Reply(response.status, response.bodyAsText())
            }
        }
        return checkNotNull(reply)
    }

    /** Wrong tries of [name] from [address] with the verifier of seed 2, which is never the right one for these accounts. */
    private fun wrongTries(name: String, address: String, times: Int) {
        repeat(times) { runBlocking { accountStore.verify(name, AccountFixtures.verifier(2), address) } }
    }

    /** The answer for the right verifier (seed 1) of [name] from [address]. */
    private fun rightFrom(name: String, address: String): VerifyResult =
        runBlocking { accountStore.verify(name, AccountFixtures.verifier(1), address) }

    /** The rows of one folded name in the wrong-password table, read straight from the table. */
    private fun rowsOf(name: String): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count(*) FROM signin_attempts WHERE username_lower = ?").use { statement ->
                statement.setString(1, name)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }
    }

    /** The pair row of [name] for [address] as one text, or none. */
    private fun pairOf(name: String, address: String): String {
        val info = runBlocking { accountStore.attempts.attemptOf(name, address) }
        return if (info == null) "none" else "${info.wrongCount}/${info.lockedUntilMs}/${info.lastAttemptMs}"
    }

    private fun resolves(text: String): Boolean = runBlocking { tokenStore.resolve(text) } != null

    /** Registers alice (verifier seed 1) and makes five wrong tries from [addressA], so alice has two rows and is locked there. */
    private fun registerLockedAlice(): Long {
        val alice = register("alice", 1)
        wrongTries("alice", addressA, 5)
        return alice
    }

    /** The refused request leaves the account, its tokens and the wrong-password rows of alice as they were. */
    private fun assertRefused(label: String, alice: Long, bearer: String?, requestBody: String, status: HttpStatusCode, body: String) {
        val before = stateOf(alice)
        val rows = rowsOf("alice")
        assertAnswer(label, postUnlock(bearer, requestBody), status, body)
        assertEquals("sync-api: $label changed the account", before, stateOf(alice))
        assertEquals("sync-api: $label deleted wrong-password rows", rows, rowsOf("alice"))
    }

    // ---------- refusals of the caller ----------

    @Test
    fun `no token and a malformed token and a revoked token get 401 with the admin body`() {
        startAdmin()
        val alice = registerLockedAlice()
        val revoked = SyncRouteTestSupport.issuedSession(tokenStore, adminId)
        runBlocking { tokenStore.revokeSession(revoked.tokenId) }
        assertRefused("no token", alice, null, nameBody("alice"), HttpStatusCode.Unauthorized, adminUnauthorizedBody)
        assertRefused("malformed token", alice, "C".repeat(42), nameBody("alice"), HttpStatusCode.Unauthorized, adminUnauthorizedBody)
        assertRefused("revoked token", alice, revoked.secret.reveal(), nameBody("alice"), HttpStatusCode.Unauthorized, adminUnauthorizedBody)
    }

    @Test
    fun `a user session gets 403 and changes nothing`() {
        startAdmin()
        val alice = registerLockedAlice()
        val bobText = sessionToken(register("bob", 3))
        assertRefused("user session", alice, bobText, nameBody("alice"), HttpStatusCode.Forbidden, adminForbiddenBody)
    }

    @Test
    fun `a transcribe agent token of the admin gets 403 and changes nothing`() {
        startAdmin()
        val alice = registerLockedAlice()
        val agent = SyncRouteTestSupport.agentToken(tokenStore, adminId)
        assertRefused("transcribe agent", alice, agent, nameBody("alice"), HttpStatusCode.Forbidden, adminForbiddenBody)
    }

    @Test
    fun `a user session with a garbage name gets 403 and not 404`() {
        startAdmin()
        val alice = registerLockedAlice()
        val bobText = sessionToken(register("bob", 3))
        assertRefused("user session with a garbage name", alice, bobText, nameBody("a b"), HttpStatusCode.Forbidden, adminForbiddenBody)
    }

    // ---------- success ----------

    @Test
    fun `an admin session unlocks the account with 204 and an empty body`() {
        val adminText = startAdmin()
        registerLockedAlice()
        assertAnswer("admin session", postUnlock(adminText, nameBody("alice")), HttpStatusCode.NoContent, "")
    }

    @Test
    fun `an admin scoped agent token unlocks the account with 204`() {
        startAdmin()
        registerLockedAlice()
        assertAnswer("admin agent", postUnlock(adminAgentText(adminId), nameBody("alice")), HttpStatusCode.NoContent, "")
    }

    // ---------- body size and shape ----------

    @Test
    fun `a body over 4096 bytes gets 413 and changes nothing`() {
        val adminText = startAdmin()
        val alice = registerLockedAlice()
        assertRefused("body of 4097 bytes", alice, adminText, " ".repeat(4097), HttpStatusCode.PayloadTooLarge, tooLargeBody)
    }

    @Test
    fun `a body of exactly 4096 bytes is not refused for its size`() {
        val adminText = startAdmin()
        registerLockedAlice()
        val head = "{\"username\":\"alice\""
        val body = head + " ".repeat(4096 - head.length - 1) + "}"
        assertEquals("sync-api: the test body length", 4096, body.length)
        assertAnswer("body of 4096 bytes", postUnlock(adminText, body), HttpStatusCode.NoContent, "")
    }

    @Test
    fun `a body that is not exactly one string member named username gets 400 and changes nothing`() {
        val adminText = startAdmin()
        val alice = registerLockedAlice()
        val refused = listOf(
            "{}",
            """{"username":"alice","extra":"x"}""",
            """{"username":"alice","username":"alice"}""",
            """{"username":null}""",
            """{"username":5}""",
            """["alice"]""",
        )
        for ((index, body) in refused.withIndex()) {
            assertRefused("body shape $index", alice, adminText, body, HttpStatusCode.BadRequest, badRequestBody)
        }
    }

    // ---------- names ----------

    @Test
    fun `an invalid or unknown name gets 404 with the exact body and changes nothing`() {
        val adminText = startAdmin()
        val alice = registerLockedAlice()
        for ((index, name) in listOf("x".repeat(65), "a b", "").withIndex()) {
            assertRefused("invalid name $index", alice, adminText, nameBody(name), HttpStatusCode.NotFound, notFoundBody)
        }
        assertRefused("unknown name", alice, adminText, nameBody("Nobody"), HttpStatusCode.NotFound, notFoundBody)
    }

    // ---------- what the unlock deletes ----------

    @Test
    fun `an unlock with the name in capitals deletes every wrong-password row of that name and leaves another name's rows`() {
        val adminText = startAdmin()
        register("alice", 1)
        register("bob", 3)
        wrongTries("alice", addressA, 5)
        wrongTries("alice", addressB, 5)
        wrongTries("bob", addressA, 3)
        assertEquals("setup: alice has a name row and two pair rows", 3L, rowsOf("alice"))
        assertEquals("setup: bob has a name row and a pair row", 2L, rowsOf("bob"))
        val bobName = attemptsOf("bob")
        val bobPair = pairOf("bob", addressA)
        assertAnswer("unlock in capitals", postUnlock(adminText, nameBody("ALICE")), HttpStatusCode.NoContent, "")
        assertEquals("sync-api: every row of alice is gone", 0L, rowsOf("alice"))
        assertEquals("sync-api: the rows of bob are kept", 2L, rowsOf("bob"))
        assertEquals("sync-api: the name row of bob is untouched", bobName, attemptsOf("bob"))
        assertEquals("sync-api: the pair row of bob is untouched", bobPair, pairOf("bob", addressA))
    }

    @Test
    fun `after an unlock the right password from the locked address verifies at once`() {
        val adminText = startAdmin()
        registerLockedAlice()
        assertEquals("setup: alice is locked from address A", VerifyResult.Locked, rightFrom("alice", addressA))
        assertAnswer("unlock", postUnlock(adminText, nameBody("alice")), HttpStatusCode.NoContent, "")
        assertTrue("sync-api: the right password from address A verifies", rightFrom("alice", addressA) is VerifyResult.Verified)
    }

    @Test
    fun `after an unlock the sessions of the account still work and no token is revoked`() {
        val adminText = startAdmin()
        val alice = registerLockedAlice()
        val aliceText = sessionToken(alice)
        val tokensBefore = tokenStateOf(temp, alice)
        assertAnswer("unlock", postUnlock(adminText, nameBody("alice")), HttpStatusCode.NoContent, "")
        assertEquals("sync-api: no token of alice changed", tokensBefore, tokenStateOf(temp, alice))
        assertTrue("sync-api: the session of alice still resolves", resolves(aliceText))
        assertTrue("sync-api: the admin session still resolves", resolves(adminText))
    }
}
