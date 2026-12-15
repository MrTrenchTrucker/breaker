package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The fixed sentence of the reason, and its place directly before the complete-reset reason. */
class ChangePasswordSentenceTest {
    @Test
    fun `the reason sits directly before the complete-reset reason`() {
        val entries = AuthFailureReason.entries
        assertSame(AuthFailureReason.PASSWORD_CHANGE_REFUSED, entries[entries.indexOf(AuthFailureReason.COMPLETE_RESET_REFUSED) - 1])
    }

    @Test
    fun `the failure carries the fixed sentence and no wait`() {
        val failure = AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED)
        assertEquals("The password change was refused.", failure.message)
        assertNull(failure.retryAfterSeconds)
    }

    @Test
    fun `the sentence names no input and no cause`() {
        val sentence = AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED).message
        assertFalse(sentence!!.contains("PASSWORD_CHANGE_REFUSED"))
        assertFalse(sentence.any { it.isDigit() })
    }
}
