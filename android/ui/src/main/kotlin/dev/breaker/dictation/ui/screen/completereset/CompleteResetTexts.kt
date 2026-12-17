package dev.breaker.dictation.ui.screen.completereset

/*
 * The fixed words of the complete a reset screen. The screen shows these and no other sentence of its
 * own; a server failure shows the module's own sentence instead.
 */

internal object CompleteResetTexts {

    /** The screen title, and the words the sign-in face shows for the switch to this screen. */
    const val TITLE = "Complete a reset"

    /** The caption of the box for the user name. */
    const val USERNAME_LABEL = "Username"

    /** The caption of the box for the reset code. */
    const val CODE_LABEL = "Reset code"

    /** The caption of the box for the new password. */
    const val NEW_LABEL = "New password"

    /** The caption of the box that repeats the new password. */
    const val AGAIN_LABEL = "New password again"

    /** The text of the one control that submits the reset. */
    const val SUBMIT = "Complete reset"

    /** The line shown while the reset is in flight. */
    const val BUSY = "Completing the reset. This takes a few seconds."

    /** The line shown when the two new passwords are not the same. */
    const val MISMATCH = "The two new passwords are not the same."

    /** The line shown when the reset is done and the phone is signed in. */
    const val DONE = "Your password is reset, and you are signed in."
}
