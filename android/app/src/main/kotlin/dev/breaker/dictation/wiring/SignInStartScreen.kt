package dev.breaker.dictation.wiring

import dev.breaker.dictation.ui.SignInStartControl

/**
 * The glue between the start control and the sign-in wiring. The browser opener and the server
 * address are passed in, so this class needs no Android type and no view of its own. [onSignedIn]
 * draws the settings again, so their signed-out lines go when the finished sign-in shows.
 */
class SignInStartScreen(
    private val wiring: SignInStartWiring,
    private val control: SignInStartControl,
    private val openBrowser: (String) -> Boolean,
    private val serverUrl: () -> String,
    private val onSignedIn: () -> Unit = {},
) {

    /** A tap on the start control: start a sign-in and show what happened. */
    fun onTap() {
        when (val outcome = wiring.start(serverUrl())) {
            is SignInStartOutcome.Open -> {
                control.opening()
                if (openBrowser(outcome.url)) {
                    control.waiting()
                } else {
                    wiring.cancel()
                    control.refused(false)
                }
            }
            SignInStartOutcome.NoServer -> control.refused(true)
            SignInStartOutcome.BadAddress -> control.refused(false)
            SignInStartOutcome.Finishing -> control.waiting()
        }
    }

    /**
     * A tap on Cancel: drop the waiting sign-in, so its answer is refused, and show the control ready again.
     * While its answer is being exchanged it cannot be dropped: the control keeps waiting for the result.
     */
    fun onCancel() {
        if (wiring.cancel()) control.idle() else control.waiting()
    }

    /** The screen came back to the front: show a finished or unfinished return, otherwise nothing. */
    fun onResume(state: SignInReturnState?) {
        when (state) {
            SignInReturnState.NOT_FINISHED -> control.returned(false)
            SignInReturnState.TAKEN -> {
                onSignedIn()
                control.returned(true)
            }
            SignInReturnState.IGNORED, SignInReturnState.NO_ATTEMPT, null -> Unit
        }
    }
}
