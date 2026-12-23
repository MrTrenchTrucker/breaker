package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import org.junit.Assert.assertEquals
import org.junit.Test

/** The mapping from one change call to its outcome: each case is one line of [outcomeOf]. */
class ChangePasswordOutcomeTest {

    @Test
    fun `a key version answer is a done change`() {
        assertEquals(ChangeOutcome.Done, outcomeOf { 7 })
    }

    @Test
    fun `a null answer means no session and is not a failure with no line`() {
        assertEquals(ChangeOutcome.NoSession, outcomeOf { null })
    }

    @Test
    fun `a refused change is held and never shown as a failure`() {
        assertEquals(
            ChangeOutcome.Held,
            outcomeOf { throw AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED) },
        )
    }

    @Test
    fun `a wrong current password is a wrong-current outcome and not the sign-in sentence`() {
        assertEquals(
            ChangeOutcome.WrongCurrent,
            outcomeOf { throw AuthFailure(AuthFailureReason.BAD_CREDENTIALS) },
        )
    }

    @Test
    fun `any other server failure shows its own fixed sentence`() {
        assertEquals(
            ChangeOutcome.Failed("The password is too short."),
            outcomeOf { throw AuthFailure(AuthFailureReason.WEAK_PASSWORD) },
        )
    }

    @Test
    fun `a change that may have gone through shows the sentence for it`() {
        assertEquals(
            ChangeOutcome.Failed(
                "The change may have gone through. Sign out, then sign in with the new password. If that is refused, use the old one.",
            ),
            outcomeOf { throw AuthFailure(AuthFailureReason.SERVER_UNREACHABLE, changeMayBeDone = true) },
        )
    }

    @Test
    fun `any other exception is a failure with no line`() {
        assertEquals(
            ChangeOutcome.Failed(null),
            outcomeOf { throw RuntimeException("not a server sentence") },
        )
    }
}
