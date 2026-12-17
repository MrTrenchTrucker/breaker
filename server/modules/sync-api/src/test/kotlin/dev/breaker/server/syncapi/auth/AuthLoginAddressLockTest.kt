package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.db.TestDatabases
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
import org.junit.Assert.assertNull
import org.junit.Test

/** One answer with its Retry-After header, read while the test application is open. */
private class AddressAnswer(val status: HttpStatusCode, val body: String, val retryAfter: String?)

/**
 * The address lock: five wrong tries lock one name for one address key, while the name row counts every address.
 * Two callers are played through the peer header of the counter store's peerOf seam.
 */
internal class AuthLoginAddressLockTest : ResetRouteTestBase() {

    private val peerHeader = "X-Test-Peer"
    private val addressA = "10.0.0.1"
    private val addressB = "10.0.0.2"

    private fun playedCounters(): RateLimitCounterStore =
        RateLimitCounterStore(temp.db, clock, peerOf = { call -> call.request.headers[peerHeader].orEmpty() })

    private fun loginFrom(peer: String, name: String, verifierBytes: ByteArray): AddressAnswer {
        var answer: AddressAnswer? = null
        runBlocking {
            testApplication {
                application { authLoginRoute(accountStore, tokenStore, playedCounters()) }
                val response = client.post(loginPath) {
                    header(peerHeader, peer)
                    contentType(ContentType.Application.Json)
                    setBody("""{"username":"$name","auth_verifier":"${textOf(verifierBytes)}"}""")
                }
                answer = AddressAnswer(response.status, response.bodyAsText(), response.headers[HttpHeaders.RetryAfter])
            }
        }
        return checkNotNull(answer)
    }

    private fun changeFrom(peer: String, bearer: String, body: String): AddressAnswer {
        var answer: AddressAnswer? = null
        runBlocking {
            testApplication {
                application { authChangePasswordRoute(accountStore, tokenStore, playedCounters()) }
                val response = client.post(changePath) {
                    header(peerHeader, peer)
                    header(HttpHeaders.Authorization, "Bearer $bearer")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                answer = AddressAnswer(response.status, response.bodyAsText(), response.headers[HttpHeaders.RetryAfter])
            }
        }
        return checkNotNull(answer)
    }

    /** The rows of one folded name in signin_attempts: the name row and every address row together. */
    private fun signinRowsOf(folded: String): Long = runBlocking {
        temp.db.transaction { connection ->
            // The literal is the name of the calling test, never input.
            TestDatabases.longs(connection, "SELECT count(*) FROM signin_attempts WHERE username_lower = '$folded'").single()
        }
    }

    @Test
    fun `five wrong logins lock the name for one address and the sixth answers 423 with the fixed body and no Retry-After`() {
        keyedAccount("alice", 1)
        for (step in 1..5) {
            val reply = loginFrom(addressA, "alice", wrongVerifierBytes)
            assertEquals("sync-api: wrong try $step from address A", HttpStatusCode.Unauthorized, reply.status)
        }
        val sixth = loginFrom(addressA, "alice", wrongVerifierBytes)
        assertEquals("sync-api: sixth try from address A", HttpStatusCode.Locked, sixth.status)
        assertEquals("sync-api: sixth try body", lockedBody, sixth.body)
        assertNull("sync-api: a locked name has no Retry-After header", sixth.retryAfter)
    }

    @Test
    fun `a right password from the locked address inside the wait answers the same 423`() {
        keyedAccount("alice", 1)
        repeat(5) { loginFrom(addressA, "alice", wrongVerifierBytes) }
        val right = loginFrom(addressA, "alice", oldVerifierBytes)
        assertEquals("sync-api: right password inside the wait", HttpStatusCode.Locked, right.status)
        assertEquals("sync-api: right password body is the locked body", lockedBody, right.body)
        assertNull("sync-api: no Retry-After on the right password inside the wait", right.retryAfter)
    }

    @Test
    fun `a sixth wrong login from another address answers 401 and the name row counts six`() {
        keyedAccount("alice", 1)
        repeat(5) { loginFrom(addressA, "alice", wrongVerifierBytes) }
        val fromB = loginFrom(addressB, "alice", wrongVerifierBytes)
        assertEquals("sync-api: the sixth wrong try from address B", HttpStatusCode.Unauthorized, fromB.status)
        assertEquals("sync-api: the sixth wrong try body from address B", loginRefusedBody, fromB.body)
        assertEquals("sync-api: the name row counts all six wrong tries", 6L, wrongCountOf("alice"))
    }

    @Test
    fun `a locked address gets the same 423 on change-password and the account is unchanged`() {
        val id = keyedAccount("alice", 1)
        repeat(5) { loginFrom(addressA, "alice", wrongVerifierBytes) }
        val session = sessionToken(id)
        val before = snapshotOf(id)
        val answer = changeFrom(addressA, session, validChangeBody())
        assertEquals("sync-api: change from the locked address", HttpStatusCode.Locked, answer.status)
        assertEquals("sync-api: change body is the locked body", lockedBody, answer.body)
        assertNull("sync-api: no Retry-After on the locked change", answer.retryAfter)
        assertUnchanged(id, before, "the change from the locked address")
    }

    @Test
    fun `a password change clears every signin row of the name and each address row`() {
        val id = keyedAccount("alice", 1)
        val session = sessionToken(id)
        loginFrom(addressB, "alice", wrongVerifierBytes)
        repeat(2) { loginFrom(addressA, "alice", wrongVerifierBytes) }
        assertEquals("sync-api: the name row and the rows of A and B before the change", 3L, signinRowsOf("alice"))
        val answer = changeFrom(addressA, session, validChangeBody())
        assertEquals("sync-api: change from address A", HttpStatusCode.OK, answer.status)
        assertEquals("sync-api: change body", """{"key_version":2}""", answer.body)
        assertEquals("sync-api: no signin row of the name after the change", 0L, signinRowsOf("alice"))
    }

    @Test
    fun `an admin reset clears every signin row of the name`() {
        val adminText = startAdmin()
        register("alice", 2)
        loginFrom(addressB, "alice", wrongVerifierBytes)
        repeat(2) { loginFrom(addressA, "alice", wrongVerifierBytes) }
        assertEquals("sync-api: the name row and the rows of A and B before the reset", 3L, signinRowsOf("alice"))
        resetAs(adminText, "ALICE")
        assertEquals("sync-api: no signin row of the name after the reset", 0L, signinRowsOf("alice"))
    }
}
