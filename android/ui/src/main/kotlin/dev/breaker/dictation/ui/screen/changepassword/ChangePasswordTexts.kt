package dev.breaker.dictation.ui.screen.changepassword

/*
 * The fixed words of the change password screen. The screen shows these and no other sentence of its
 * own; a server failure shows the module's own sentence instead.
 */

internal object ChangePasswordTexts {

    /** The screen title, and the text of the entry row that opens the screen. */
    const val TITLE = "Change password"

    /** The caption of the box for the current password. */
    const val CURRENT_LABEL = "Current password"

    /** The caption of the box for the new password. */
    const val NEW_LABEL = "New password"

    /** The caption of the box that repeats the new password. */
    const val AGAIN_LABEL = "New password again"

    /** The text of the one control that submits the change. */
    const val SUBMIT = "Change password"

    /** The line shown while the change is in flight. */
    const val BUSY = "Changing your password. This takes a few seconds."

    /** The line shown when the two new passwords are not the same. */
    const val MISMATCH = "The two new passwords are not the same."

    /** The line shown when the change is refused for now (a held key, a reset waiting to be completed, an account with no keys, or a key version that moved): a new sign-in settles it. */
    const val HELD = "Your password could not be changed now. Sign in again, then try once more."

    /** The line shown when the change is done. */
    const val DONE = "Your password is changed. Your other devices are signed out."

    /** The words after the done line when a single agent result could not be saved. */
    const val LOST_SINGLE = "1 agent result could not be saved and was lost."

    /** The words after the number when more than a single agent result could not be saved. */
    const val LOST_SEVERAL = "agent results could not be saved and were lost."

    /** The sentence that tells how many agent results are lost; [count] is above zero. */
    fun lostResults(count: Int): String = if (count == 1) LOST_SINGLE else "$count $LOST_SEVERAL"

    /** The question's sentence when a single agent result cannot be saved. */
    const val ASK_SINGLE = "1 agent result cannot be saved and would be lost."

    /** The words after the number when more than a single agent result cannot be saved. */
    const val ASK_SEVERAL = "agent results cannot be saved and would be lost."

    /** The sentence that asks, before a change, about [count] agent results; [count] is above zero. */
    fun lostQuestion(count: Int): String = if (count == 1) ASK_SINGLE else "$count $ASK_SEVERAL"

    /** The text of the control that changes the password although results would be lost. */
    const val ANYWAY = "Change the password anyway"

    /** The text of the control that keeps the password and the results. */
    const val LEAVE = "Leave it"

    /** The line shown after the person leaves the question. */
    const val NOT_CHANGED = "Your password was not changed."

    /** The line shown for a change that is not sent because an earlier one has no answer. */
    const val ANOTHER_RUNNING = "Another password change is still running. Wait a moment, then try again."

    /** The line shown when the server did not accept the current password. */
    const val WRONG_CURRENT = "The current password was not accepted."

    /** The line shown when there is no session to change the password with. */
    const val SIGN_IN_AGAIN = "Sign in again, then try once more."
}
