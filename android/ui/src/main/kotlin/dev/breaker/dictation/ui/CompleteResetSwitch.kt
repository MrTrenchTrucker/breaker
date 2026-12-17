package dev.breaker.dictation.ui

/*
 * The switch to the reset face on the sign-in screen.
 *
 * The view that createAuthView returns implements this interface, so the app can attach the switch
 * after it builds the view. Nothing else in this module reads it.
 */

/** Lets the app attach the reset switch to the sign-in screen. */
interface CompleteResetSwitch {
    /**
     * The action the app runs when the user taps the reset switch. Null means no switch is shown,
     * and a tap does nothing. Setting it draws the screen again.
     */
    var onCompleteReset: (() -> Unit)?
}
