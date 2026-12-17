package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * The reset outcome mapping over plain blocks: a normal return, an auth failure with its own sentence, and any other
 * exception with no line.
 */
class ResetOutcomeTest {

    @Test
    fun `a normal return is done`() {
        assertEquals(ResetOutcome.Done, resetOutcomeOf { })
    }

    @Test
    fun `an auth failure is failed with its own sentence`() {
        val failure = AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        assertNotNull("the failure must carry a sentence for this test to mean anything", failure.message)
        assertEquals(ResetOutcome.Failed(failure.message), resetOutcomeOf { throw failure })
    }

    @Test
    fun `a refused change is failed with its own sentence too`() {
        val failure = AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED)
        assertNotNull("the failure must carry a sentence for this test to mean anything", failure.message)
        assertEquals(ResetOutcome.Failed(failure.message), resetOutcomeOf { throw failure })
    }

    @Test
    fun `an illegal state is failed with no line`() {
        assertEquals(ResetOutcome.Failed(null), resetOutcomeOf { throw IllegalStateException("reset broke") })
    }
}
