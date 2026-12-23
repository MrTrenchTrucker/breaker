package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.ui.CompleteResetControl

/**
 * The one call a reset submit makes: the username, the one-time reset code and the new password, in that order.
 * A normal return is a reset the server accepted; any failure is thrown.
 */
internal fun interface ResetCompleter {
    fun complete(username: String, resetCode: CharArray, replacement: CharArray)
}

/**
 * The reset call with [after] behind it: [after] runs once, on the thread of the call, when [inner] has returned.
 * A reset that fails throws out of [inner] and runs nothing.
 */
internal fun finishingReset(inner: ResetCompleter, after: () -> Unit): ResetCompleter =
    ResetCompleter { username, resetCode, replacement ->
        inner.complete(username, resetCode, replacement)
        after()
    }

/**
 * What a reset submit settled to. [Done] is a reset the server accepted. [Failed] carries the module's own sentence
 * to show, or null for no line.
 */
internal sealed interface ResetOutcome {
    data object Done : ResetOutcome
    data class Failed(val line: String?) : ResetOutcome
}

/**
 * Maps one reset call to its outcome. A normal return is [ResetOutcome.Done]. An AuthFailure is a failure that
 * carries its own fixed sentence, so it is [ResetOutcome.Failed] with that sentence. Any other Exception is a
 * failure with no line. Nothing is rethrown. This file writes no sentence of its own.
 */
internal fun resetOutcomeOf(block: () -> Unit): ResetOutcome =
    try {
        block()
        ResetOutcome.Done
    } catch (failure: AuthFailure) {
        ResetOutcome.Failed(failure.message)
    } catch (failure: Exception) {
        ResetOutcome.Failed(null)
    }

/**
 * The reset submit handler. It hands the three values to the completer on [background], zeros the reset code and
 * the new password in its own finally, and posts the answer on [main]. A Done answer sets the session live first,
 * then tells the control done. A Failed answer tells the control its line and leaves the session-live state alone.
 */
internal class ResetSubmitHandler(
    private val completer: ResetCompleter,
    private val live: SessionLiveState,
    private val main: MainPost,
    private val background: Background,
) {
    /** The control the answers go to; null while no view is open. */
    var control: CompleteResetControl? = null

    fun submit(username: String, resetCode: CharArray, replacement: CharArray) {
        background.submit {
            val outcome = try {
                resetOutcomeOf { completer.complete(username, resetCode, replacement) }
            } finally {
                resetCode.fill('\u0000')
                replacement.fill('\u0000')
            }
            main.post { answer(outcome) }
        }
    }

    private fun answer(outcome: ResetOutcome) {
        when (outcome) {
            ResetOutcome.Done -> {
                live.setLive(true)
                control?.done()
            }
            is ResetOutcome.Failed -> control?.failed(outcome.line)
        }
    }
}
