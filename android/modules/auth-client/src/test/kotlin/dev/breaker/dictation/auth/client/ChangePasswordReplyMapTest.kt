package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The change-password reply map: every status the server can answer, and the reason each gives. */
class ChangePasswordReplyMapTest {
    private fun reply(status: Int, body: String = "", headers: List<Pair<String, String>> = emptyList()) =
        AuthHttpReply(status, body.toByteArray(Charsets.UTF_8), headers)

    private fun reasonFor(status: Int, headers: List<Pair<String, String>> = emptyList()) =
        assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.changePassword(reply(status, "", headers))
        }.reason

    @Test
    fun `a 200 with the key version gives the new version`() {
        assertEquals(7, ServerAuthReplies.changePassword(reply(200, keysReplyBody(7))))
    }

    @Test
    fun `a 200 whose body is not the keys shape is an unreadable reply`() {
        val bodies = listOf(
            "", "{}", "[]", "null", "{\"key_version\":0}", "{\"key_version\":-1}",
            "{\"key_version\":\"7\"}", "{\"key_version\":7,\"extra\":1}", "not json",
        )
        for (body in bodies) {
            val failure = assertThrows(AuthFailure::class.java) {
                ServerAuthReplies.changePassword(reply(200, body))
            }
            assertEquals(AuthFailureReason.UNREADABLE_REPLY, failure.reason)
        }
    }

    @Test
    fun `a refused session and a wrong old verifier are the same refusal`() {
        assertEquals(AuthFailureReason.BAD_CREDENTIALS, reasonFor(401))
    }

    @Test
    fun `a refused change is the fixed refusal`() {
        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, reasonFor(409))
    }

    @Test
    fun `a locked name is the locked name`() {
        assertEquals(AuthFailureReason.NAME_LOCKED, reasonFor(423))
    }

    @Test
    fun `a rate limit carries the server's wait`() {
        val limited = assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.changePassword(reply(429, "", listOf("Retry-After" to "45")))
        }
        assertEquals(AuthFailureReason.RATE_LIMITED, limited.reason)
        assertEquals(45, limited.retryAfterSeconds)
        val noHeader = assertThrows(AuthFailure::class.java) {
            ServerAuthReplies.changePassword(reply(429, ""))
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
    fun `any other status is a server error`() {
        for (status in listOf(404, 418, 500, 503)) {
            assertEquals(AuthFailureReason.SERVER_ERROR, reasonFor(status))
        }
    }

    @Test
    fun `the named wrapper is the keys reply parse`() {
        assertEquals(7, AuthDecoder.changePasswordReply(keysReplyBody(7)))
        assertThrows(AuthDecodeException::class.java) { AuthDecoder.changePasswordReply("{}") }
    }
}
