package dev.breaker.dictation.ui.screen.changepassword

import java.util.Arrays

/*
 * The change password screen's memory, and the one place its submit is turned into state.
 *
 * A submit compares the two new passwords. When they differ the state becomes a mismatch and the
 * callback is not called. When they agree the state becomes busy and the callback is called exactly
 * once, with its own copies of the current and the new password. The three arrays the caller passed in
 * are zero-filled in a finally, on every path. While a change is in flight (busy) a second submit
 * changes nothing and fires no callback. Call it from one thread at a time: it holds no lock.
 *
 * A question about lost agent results keeps the app's two answers, and no password, until the person
 * picks one or the state moves on.
 */

internal class ChangePasswordIntentHandler(
    private val onSubmit: (current: CharArray, replacement: CharArray) -> Unit,
) {

    private var state: ChangePasswordState = ChangePasswordState.Idle
        set(value) {
            field = value
            if (value !is ChangePasswordState.AskingLostResults) {
                onAnyway = null
                onLeave = null
            }
        }

    /** The app's answers to the question on screen; both null when no question stands. */
    private var onAnyway: (() -> Unit)? = null
    private var onLeave: (() -> Unit)? = null

    /** The state as it stands now. */
    fun current(): ChangePasswordState = state

    /**
     * Compares the typed arrays and, when the two new passwords agree, calls [onSubmit] exactly once.
     * [again] is only compared, never handed on. All three arrays the caller passed in are zero-filled
     * in the finally, whichever path returns or throws.
     */
    fun submit(current: CharArray, replacement: CharArray, again: CharArray): ChangePasswordState {
        try {
            if (state is ChangePasswordState.Busy) {
                return state
            }
            if (!Arrays.equals(replacement, again)) {
                state = ChangePasswordState.Mismatch
                return state
            }
            state = ChangePasswordState.Busy
            onSubmitOnce(current, replacement)
            return state
        } finally {
            current.fill('\u0000')
            replacement.fill('\u0000')
            again.fill('\u0000')
        }
    }

    /**
     * Calls [onSubmit] once with its own copies of [current] and [replacement], made here and nowhere
     * else. The callback owns the copies. If the callback throws, both copies are zero-filled here and
     * the same failure is rethrown.
     */
    private fun onSubmitOnce(current: CharArray, replacement: CharArray) {
        val ownCurrent = current.copyOf()
        val ownReplacement = replacement.copyOf()
        try {
            onSubmit(ownCurrent, ownReplacement)
        } catch (failure: Throwable) {
            ownCurrent.fill('\u0000')
            ownReplacement.fill('\u0000')
            throw failure
        }
    }

    /** Moves the state to busy: the change is in flight. */
    fun busy(): ChangePasswordState {
        state = ChangePasswordState.Busy
        return state
    }

    /** Moves the state to held: the change was refused for now. */
    fun held(): ChangePasswordState {
        state = ChangePasswordState.Held
        return state
    }

    /** Moves the state to done: the change is finished. */
    fun done(): ChangePasswordState {
        state = ChangePasswordState.Done
        return state
    }

    /**
     * Moves the state to done with [lostResults] agent results lost. Zero or less loses nothing, so
     * the state is the plain done state.
     */
    fun done(lostResults: Int): ChangePasswordState {
        if (lostResults <= 0) {
            return done()
        }
        state = ChangePasswordState.DoneWithLostResults(lostResults)
        return state
    }

    /** Moves the state to the question about [lostResults] agent results and keeps the two answers. */
    fun ask(lostResults: Int, anyway: () -> Unit, leave: () -> Unit): ChangePasswordState {
        state = ChangePasswordState.AskingLostResults(lostResults)
        onAnyway = anyway
        onLeave = leave
        return state
    }

    /** "Change the password anyway": the state is busy and the app is told once. Without a question, nothing. */
    fun anyway(): ChangePasswordState {
        val answer = onAnyway ?: return state
        state = ChangePasswordState.Busy
        answer()
        return state
    }

    /** "Leave it": the state says nothing changed and the app is told once. Without a question, nothing. */
    fun leaveIt(): ChangePasswordState {
        val answer = onLeave ?: return state
        state = ChangePasswordState.LeftUnchanged
        answer()
        return state
    }

    /** Moves the state to wrong current password: the server did not accept it. */
    fun wrongCurrent(): ChangePasswordState {
        state = ChangePasswordState.WrongCurrent
        return state
    }

    /** Moves the state to sign in again: there is no session to change the password with. */
    fun signInAgain(): ChangePasswordState {
        state = ChangePasswordState.SignInAgain
        return state
    }

    /** Moves the state to failed with [line], or back to idle when [line] is null. */
    fun failed(line: String?): ChangePasswordState {
        state = if (line == null) ChangePasswordState.Idle else ChangePasswordState.Failed(line)
        return state
    }

    /** Asks for a redraw; the state held does not change. */
    fun refresh(): ChangePasswordState = state
}
