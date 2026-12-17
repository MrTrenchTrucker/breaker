package dev.breaker.dictation.ui.screen.completereset

import java.util.Arrays

/*
 * The complete a reset screen's memory, and the one place its submit is turned into state.
 *
 * A submit compares the two new passwords. When they differ the state becomes a mismatch and the
 * callback is not called. When they agree the state becomes busy and the callback is called exactly
 * once, with the typed user name and its own copies of the reset code and the new password. The three
 * arrays the caller passed in are zero-filled in a finally, on every path. While a reset is in flight
 * (busy) a second submit changes nothing and fires no callback. Call it from one place at a time: it
 * holds no guard of its own.
 */

internal class CompleteResetIntentHandler(
    private val onSubmit: (username: String, resetCode: CharArray, replacement: CharArray) -> Unit,
) {

    private var state: CompleteResetState = CompleteResetState.Idle

    /** The state as it stands now. */
    fun current(): CompleteResetState = state

    /**
     * Compares the two new passwords and, when they agree, calls [onSubmit] exactly once. [again] is only
     * compared, never handed on. All three arrays the caller passed in are zero-filled in the finally,
     * whichever path returns or throws. No check is made here of the user name or of any length.
     */
    fun submit(username: String, code: CharArray, replacement: CharArray, again: CharArray): CompleteResetState {
        try {
            if (state is CompleteResetState.Busy) {
                return state
            }
            if (!Arrays.equals(replacement, again)) {
                state = CompleteResetState.Mismatch
                return state
            }
            state = CompleteResetState.Busy
            onSubmitOnce(username, code, replacement)
            return state
        } finally {
            code.fill('\u0000')
            replacement.fill('\u0000')
            again.fill('\u0000')
        }
    }

    /**
     * Calls [onSubmit] once with its own copies of [code] and [replacement], made here and nowhere else.
     * The callback owns the copies. If the callback throws, both copies are zero-filled here and the same
     * failure is rethrown.
     */
    private fun onSubmitOnce(username: String, code: CharArray, replacement: CharArray) {
        val ownCode = code.copyOf()
        val ownReplacement = replacement.copyOf()
        try {
            onSubmit(username, ownCode, ownReplacement)
        } catch (failure: Throwable) {
            ownCode.fill('\u0000')
            ownReplacement.fill('\u0000')
            throw failure
        }
    }

    /** Moves the state to busy: the reset is in flight. */
    fun busy(): CompleteResetState {
        state = CompleteResetState.Busy
        return state
    }

    /** Moves the state to done: the reset is finished. */
    fun done(): CompleteResetState {
        state = CompleteResetState.Done
        return state
    }

    /** Moves the state to failed with [line], or back to idle when [line] is null. */
    fun failed(line: String?): CompleteResetState {
        state = if (line == null) CompleteResetState.Idle else CompleteResetState.Failed(line)
        return state
    }

    /** Asks for a redraw; the state held does not change. */
    fun refresh(): CompleteResetState = state
}
