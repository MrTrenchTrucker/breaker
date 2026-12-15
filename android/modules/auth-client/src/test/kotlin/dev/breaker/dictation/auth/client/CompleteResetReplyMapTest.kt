package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The complete-reset reply map: every status the server can answer, and the reason each gives. */
class CompleteResetReplyMapTest {
    private fun reply(status: Int, body: String = "", headers: List<Pair<String, String>> = emptyList()) =
        AuthHttpReply(status, body.toByteArray(Charsets.UTF_8), headers)

    private fun reasonFor(status: Int, headers: List<Pair<String, String>> = emptyList()) =
        assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.completeReset(reply(status, "", headers))
        }.reason

    @Test
    fun `a 200 login-shaped body parses into the session reply`() {
        val parsed = ServerAuthReplies.completeReset(reply(200, loginReplyBody("tok-9", "user")))
        assertEquals("tok-9", parsed.token)
        assertEquals("user", parsed.role)
        assertEquals(1L, parsed.accountId)
        assertEquals(0, parsed.keyVersion)
    }

    @Test
    fun `a 200 whose body is not the login shape is an unreadable reply`() {
        val bodies = listOf(
            "", "[]", "null", "not json", "{}",
            "{\"role\":\"user\",\"account_id\":1,\"key_version\":0}",
            "{\"token\":\"t\",\"role\":\"user\",\"account_id\":1,\"key_version\":0,\"wrapped_dek\":\"x\"}",
        )
        for (body in bodies) {
            val failure = assertThrows(AuthFailure::class.java) {
                ServerAuthReplies.completeReset(reply(200, body))
            }
            assertEquals(AuthFailureReason.UNREADABLE_REPLY, failure.reason)
        }
    }

    @Test
    fun `a 200 with no account id is the account-id refusal`() {
        val body = "{\"token\":\"t\",\"role\":\"user\",\"key_version\":0}"
        val failure = assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.completeReset(reply(200, body))
        }
        assertEquals(AuthFailureReason.ACCOUNT_ID_MISSING, failure.reason)
    }

    @Test
    fun `the one fixed refusal is the new reason`() {
        assertEquals(AuthFailureReason.COMPLETE_RESET_REFUSED, reasonFor(401))
    }

    @Test
    fun `a rate limit carries the server's wait`() {
        val limited = assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.completeReset(reply(429, "", listOf("Retry-After" to "45")))
        }
        assertEquals(AuthFailureReason.RATE_LIMITED, limited.reason)
        assertEquals(45, limited.retryAfterSeconds)
        val noHeader = assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.completeReset(reply(429, ""))
        }
        assertNull(noHeader.retryAfterSeconds)
    }

    @Test
    fun `the states the phone cannot cause are each a server error`() {
        for (status in listOf(400, 403, 413)) {
            assertEquals(AuthFailureReason.SERVER_ERROR, reasonFor(status))
        }
    }

    @Test
    fun `a 423 is a server error here, not a locked name`() {
        assertEquals(AuthFailureReason.SERVER_ERROR, reasonFor(423))
    }

    @Test
    fun `any other status is a server error`() {
        for (status in listOf(404, 418, 500, 503)) {
            assertEquals(AuthFailureReason.SERVER_ERROR, reasonFor(status))
        }
    }

    @Test
    fun `the named wrapper is the login reply parse`() {
        val parsed = AuthDecoder.completeResetReply(loginReplyBody("tok-1", "user"))
        assertEquals("tok-1", parsed.token)
        assertThrows(AuthDecodeException::class.java) { AuthDecoder.completeResetReply("{}") }
    }
}
