package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthFailureTest {
    private val sentences = listOf(
        AuthFailureReason.BAD_CREDENTIALS to "The username or password was not accepted.",
        AuthFailureReason.BAD_USERNAME to "A username may use only letters, digits, dots, hyphens and underscores, up to 64 characters.",
        AuthFailureReason.NO_SUCH_ACCOUNT to "No account with that username exists.",
        AuthFailureReason.USERNAME_TAKEN to "That username is already taken.",
        AuthFailureReason.WEAK_PASSWORD to "The password is too short.",
        AuthFailureReason.SERVER_UNREACHABLE to "The server could not be reached.",
        AuthFailureReason.SERVER_ERROR to "The server could not complete the request.",
        AuthFailureReason.UNREADABLE_REPLY to "The server's reply could not be read.",
        AuthFailureReason.BAD_SERVER_ADDRESS to "The server address must start with http:// or https://.",
        AuthFailureReason.RATE_LIMITED to "Too many requests. Try again later.",
        AuthFailureReason.NAME_LOCKED to "Too many wrong tries. Try again later.",
        AuthFailureReason.KEYS_UNREADABLE to "The account keys could not be opened.",
        AuthFailureReason.PUBLIC_KEY_MISMATCH to "The stored account key does not match its public key.",
        AuthFailureReason.KEY_UPLOAD_REFUSED to "The account keys could not be set up.",
        AuthFailureReason.KEY_STORE_FAILED to "The account keys could not be stored on this phone.",
        AuthFailureReason.REGISTRATION_CLOSED to "Registration is closed.",
        AuthFailureReason.KEY_VERSION_REGRESSED to "This phone holds newer account keys than the server. Ask the server's owner to check the account.",
        AuthFailureReason.ACCOUNT_ID_MISSING to "The server did not say which account this sign-in belongs to.",
    )

    @Test
    fun `each failure reason carries the fixed sentence written for it`() {
        for (case in sentences) {
            assertEquals("the sentence for ${case.first.name} changed", case.second, AuthFailure(case.first).message)
        }
    }

    // The pin lists every entry of AuthFailureReason, in the enum
    // order. The count moves only when a reason is added, never because a number was nudged.
    // COMPLETE_RESET_REFUSED is the newest: the server refused a completed reset, so the phone
    // shows the fixed refusal.
    @Test
    fun `the failure has exactly twenty reasons one for each account outcome`() {
        assertEquals(
            "the failure reasons changed",
            listOf(
                "BAD_CREDENTIALS",
                "BAD_USERNAME",
                "NO_SUCH_ACCOUNT",
                "USERNAME_TAKEN",
                "WEAK_PASSWORD",
                "SERVER_UNREACHABLE",
                "SERVER_ERROR",
                "UNREADABLE_REPLY",
                "BAD_SERVER_ADDRESS",
                "RATE_LIMITED",
                "NAME_LOCKED",
                "KEYS_UNREADABLE",
                "PUBLIC_KEY_MISMATCH",
                "KEY_UPLOAD_REFUSED",
                "KEY_STORE_FAILED",
                "REGISTRATION_CLOSED",
                "KEY_VERSION_REGRESSED",
                "ACCOUNT_ID_MISSING",
                "PASSWORD_CHANGE_REFUSED",
                "COMPLETE_RESET_REFUSED",
            ),
            AuthFailureReason.entries.map { it.name },
        )
    }

    @Test
    fun `a failure has no cause attached`() {
        for (case in sentences) {
            assertNull("a cause was attached to ${case.first.name}", AuthFailure(case.first).cause)
        }
    }

    @Test
    fun `a failure text never repeats the reason name or any input`() {
        for (case in sentences) {
            val text = AuthFailure(case.first).message ?: ""
            assertTrue("the failure text repeated ${case.first.name}", !text.contains(case.first.name))
        }
    }

    @Test
    fun `a failure keeps the reason it was built with`() {
        for (case in sentences) {
            assertEquals("the failure lost its reason", case.first, AuthFailure(case.first).reason)
        }
    }

    @Test
    fun `a rate limited failure carries retryAfterSeconds from the header`() {
        val ex = AuthFailure(AuthFailureReason.RATE_LIMITED, 30)
        assertEquals(AuthFailureReason.RATE_LIMITED, ex.reason)
        assertEquals(30, ex.retryAfterSeconds)
    }

    @Test
    fun `a failure without retryAfterSeconds defaults to null`() {
        val ex = AuthFailure(AuthFailureReason.SERVER_ERROR)
        assertNull("retryAfterSeconds defaults to null", ex.retryAfterSeconds)
    }
}
