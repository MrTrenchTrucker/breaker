package dev.breaker.dictation.auth.client

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

private const val LOST_CHANGE_URL = "https://box.example/v1/auth/change-password"
private const val MAY_BE_DONE =
    "The change may have gone through. Sign out, then sign in with the new password. If that is refused, use the old one."

/**
 * What the person reads when a password change fails: from the send on, a failure that is not a
 * refusal says that the change may have gone through; every other failure keeps its own sentence.
 */
class ChangePasswordLostAnswerTest {
    /** A rig that signed in and holds keys at version 1. */
    private fun signedIn(): KeyRig {
        val rig = KeyRig()
        rig.queueBootstrap()
        rig.login()
        return rig
    }

    /** Runs a change that must fail; the last request must be the one to [lastUrl]. */
    private fun failureOf(rig: KeyRig, lastUrl: String): AuthFailure {
        val failure = assertThrows(AuthFailure::class.java) {
            rig.service().changePassword("old-phrase-of-ada".toCharArray(), "new-phrase-of-ada".toCharArray())
        }
        assertEquals("the last request sent", lastUrl, rig.urls().last())
        assertKeysStored(rig, 1)
        return failure
    }

    private fun assertMayBeDone(label: String, reason: AuthFailureReason, failure: AuthFailure) {
        assertEquals("the reason of $label", reason, failure.reason)
        assertEquals("the sentence of $label", MAY_BE_DONE, failure.message)
    }

    @Test
    fun `an answer that never comes says the change may have gone through`() {
        val rig = signedIn()
        rig.http.answer(200, saltReplyBody())
        rig.http.failWith(IOException("down"))
        assertMayBeDone("a lost answer", AuthFailureReason.SERVER_UNREACHABLE, failureOf(rig, LOST_CHANGE_URL))
        rig.http.answer(200, saltReplyBody())
        rig.http.failWith(IllegalStateException("port"))
        assertMayBeDone("a failed port", AuthFailureReason.SERVER_ERROR, failureOf(rig, LOST_CHANGE_URL))
    }

    @Test
    fun `an answer that tells no end says the change may have gone through`() {
        val rig = signedIn()
        for (status in listOf(204, 302, 500, 502, 503, 504)) {
            rig.http.answer(200, saltReplyBody())
            rig.http.answer(status, "")
            assertMayBeDone("status $status", AuthFailureReason.SERVER_ERROR, failureOf(rig, LOST_CHANGE_URL))
        }
        rig.http.answer(200, saltReplyBody())
        rig.http.answer(200, "{}")
        assertMayBeDone("an unreadable 200", AuthFailureReason.UNREADABLE_REPLY, failureOf(rig, LOST_CHANGE_URL))
    }

    @Test
    fun `new keys that cannot be stored say the change may have gone through`() {
        val rig = signedIn()
        rig.credentials.saveFailure = RuntimeException("disk full")
        rig.http.answer(200, saltReplyBody())
        rig.http.answer(200, keysReplyBody(2))
        assertMayBeDone("a failed store", AuthFailureReason.KEY_STORE_FAILED, failureOf(rig, LOST_CHANGE_URL))
    }

    @Test
    fun `a refusal keeps the sentence of its reason`() {
        val rig = signedIn()
        val refusals = listOf(
            400 to AuthFailureReason.SERVER_ERROR,
            401 to AuthFailureReason.BAD_CREDENTIALS,
            403 to AuthFailureReason.SERVER_ERROR,
            404 to AuthFailureReason.SERVER_ERROR,
            409 to AuthFailureReason.PASSWORD_CHANGE_REFUSED,
            413 to AuthFailureReason.SERVER_ERROR,
            423 to AuthFailureReason.NAME_LOCKED,
            429 to AuthFailureReason.RATE_LIMITED,
            499 to AuthFailureReason.SERVER_ERROR,
        )
        for ((status, reason) in refusals) {
            rig.http.answer(200, saltReplyBody())
            rig.http.answer(status, "")
            val failure = failureOf(rig, LOST_CHANGE_URL)
            assertEquals("the reason of status $status", reason, failure.reason)
            assertEquals("the sentence of status $status", AuthFailure(reason).message, failure.message)
        }
    }

    @Test
    fun `a failure before the change request keeps its sentence`() {
        val rig = signedIn()
        rig.http.failWith(IOException("down"))
        assertEquals("The server could not be reached.", failureOf(rig, SALT_URL).message)
        rig.http.answer(503, "")
        assertEquals("The server could not complete the request.", failureOf(rig, SALT_URL).message)
        rig.accountKeys.failOn = "wrapDek"
        rig.http.answer(200, saltReplyBody())
        assertEquals("The account keys could not be set up.", failureOf(rig, SALT_URL).message)
    }
}
