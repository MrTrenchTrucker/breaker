package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The fixed sentence of the new reason, and its place as the newest entry. */
class ChangePasswordSentenceTest {
    @Test
    fun `the new reason is the newest entry`() {
        assertSame(AuthFailureReason.PASSWORD_CHANGE_REFUSED, AuthFailureReason.entries.last())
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
