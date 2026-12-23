package dev.breaker.dictation.ui.screen.signin

/*
 * The sign-in start screen's memory, and the one place its taps are turned into state.
 *
 * A tap opens the website, also in Waiting: the person can come back without a sign-in and open the page
 * again. Only in Opening a tap does nothing, because the browser is being opened. Cancel leaves Waiting.
 * The state is set before the callback runs, so a state the callback sets is the one kept. The refusal and
 * return mappings name the state each answer shows.
 */

internal class SignInStartIntentHandler(private val onCancel: () -> Unit = {}, private val onStart: () -> Unit) {

    /** The state as it stands now. */
    private var state: SignInStartState = SignInStartState.Idle

    /** The state as it stands now. */
    fun current(): SignInStartState = state

    /** A tap on the control: opens the website unless the browser is being opened, and returns the state after it. */
    fun tap(): SignInStartState {
        if (state == SignInStartState.Opening) return state
        state = SignInStartState.Opening
        onStart()
        return state
    }

    /** A tap on Cancel: in Waiting the sign-in is dropped and the control is ready again; in any other state nothing happens. */
    fun cancel(): SignInStartState {
        if (state != SignInStartState.Waiting) return state
        state = SignInStartState.Idle
        onCancel()
        return state
    }

    /** Holds the finished state only while the session is [live]: when it is not, the control is ready to start again. */
    fun settle(live: Boolean) {
        if (!live && state == SignInStartState.ReturnedFinished) state = SignInStartState.Idle
    }

    /** Sets the state the control was told to show. */
    fun change(next: SignInStartState) {
        state = next
    }

    /** The state a refusal shows: the no-server state when no server is set, otherwise the bad-address state. */
    fun refusalState(noServer: Boolean): SignInStartState =
        if (noServer) SignInStartState.RefusedNoServer else SignInStartState.RefusedAddress

    /** The state a return shows: the finished state when the sign-in is finished, otherwise the not-finished state. */
    fun returnState(finished: Boolean): SignInStartState =
        if (finished) SignInStartState.ReturnedFinished else SignInStartState.ReturnedNotFinished

    override fun toString(): String = "SignInStartIntentHandler"
}
