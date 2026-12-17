package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.ui.ChangePasswordControl

/**
 * The one call a change-password submit makes: the current password and the new one, in that order. It answers the
 * new key version, or null when nothing was sent.
 */
internal fun interface PasswordChanger {
    fun change(current: CharArray, replacement: CharArray): Int?
}

/**
 * What a change-password submit settled to. [Failed] carries the module's own sentence to show, or null for no line.
 * [WrongCurrent] and [NoSession] carry no sentence: the view writes the line for each of them.
 */
internal sealed interface ChangeOutcome {
    data object Done : ChangeOutcome
    data object Held : ChangeOutcome
    data object WrongCurrent : ChangeOutcome
    data object NoSession : ChangeOutcome
    data class Failed(val line: String?) : ChangeOutcome
}

/**
 * Maps one change call to its outcome. A key version is a done change. A null answer means nothing was sent (no
 * stored session, or one for another address), so it is [ChangeOutcome.NoSession]. A wrong current password
 * (BAD_CREDENTIALS) is [ChangeOutcome.WrongCurrent]. A refused change (PASSWORD_CHANGE_REFUSED) is held. Any other
 * AuthFailure is a failure that carries its own fixed sentence. Any other Exception is a failure with no line.
 * Nothing is rethrown. This file writes no sentence of its own: the control shows each outcome.
 */
internal fun outcomeOf(block: () -> Int?): ChangeOutcome =
    try {
        if (block() == null) ChangeOutcome.NoSession else ChangeOutcome.Done
    } catch (failure: AuthFailure) {
        when (failure.reason) {
            AuthFailureReason.BAD_CREDENTIALS -> ChangeOutcome.WrongCurrent
            AuthFailureReason.PASSWORD_CHANGE_REFUSED -> ChangeOutcome.Held
            else -> ChangeOutcome.Failed(failure.message)
        }
    } catch (failure: Exception) {
        ChangeOutcome.Failed(null)
    }

/**
 * The change-password submit handler. It hands both arrays straight to the changer on [background], zeros both of
 * them in its own finally, and posts the answer to the control on [main]. After a done change it runs [finish] on
 * the background, once the done answer has been posted, so the success line never waits for the re-key finish,
 * which can take a while. A failure never escapes the background block.
 */
internal class ChangePasswordSubmitHandler(
    private val changer: PasswordChanger,
    private val finish: () -> Unit,
    private val main: MainPost,
    private val background: Background,
) {
    /** The control the answers go to; null while no view is open. */
    var control: ChangePasswordControl? = null

    fun submit(current: CharArray, replacement: CharArray) {
        background.submit {
            val outcome = try {
                outcomeOf { changer.change(current, replacement) }
            } finally {
                current.fill('\u0000')
                replacement.fill('\u0000')
            }
            main.post { answer(outcome) }
            if (outcome == ChangeOutcome.Done) runFinish()
        }
    }

    private fun answer(outcome: ChangeOutcome) {
        val view = control ?: return
        when (outcome) {
            ChangeOutcome.Done -> view.done()
            ChangeOutcome.Held -> view.held()
            ChangeOutcome.WrongCurrent -> view.wrongCurrent()
            ChangeOutcome.NoSession -> view.signInAgain()
            is ChangeOutcome.Failed -> view.failed(outcome.line)
        }
    }

    private fun runFinish() {
        try {
            finish()
        } catch (ignored: RuntimeException) {
            // Silent on purpose: a finish that fails keeps the held key for the next sign-in.
        }
    }
}
