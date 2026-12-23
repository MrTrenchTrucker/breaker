package dev.breaker.dictation.ui.screen.changepassword

/*
 * The change password screen's state. No state here holds the typed password: the one text a state
 * carries is the failure line, which is the module's own sentence for a server refusal.
 */

internal sealed class ChangePasswordState {

    /** Nothing is in flight and no line is shown. */
    object Idle : ChangePasswordState()

    /** The change is in flight. */
    object Busy : ChangePasswordState()

    /** The two new passwords are not the same; nothing was sent. */
    object Mismatch : ChangePasswordState()

    /** The change was refused for now (a held key, a pending reset, no keys, or a moved key version). */
    object Held : ChangePasswordState()

    /** The change is done. */
    object Done : ChangePasswordState()

    /** The change is done, and [lostResults] agent results that cannot be saved are lost with it. */
    data class DoneWithLostResults(val lostResults: Int) : ChangePasswordState()

    /** The person is asked: [lostResults] agent results cannot be saved and a change would lose them. */
    data class AskingLostResults(val lostResults: Int) : ChangePasswordState()

    /** The person left the question, so no change is sent. */
    object LeftUnchanged : ChangePasswordState()

    /** The change failed, and [text] is the line to show. */
    data class Failed(val text: String) : ChangePasswordState()

    /** The server did not accept the current password. */
    object WrongCurrent : ChangePasswordState()

    /** There is no session to change the password with; nothing was sent. */
    object SignInAgain : ChangePasswordState()

    /** The line the screen shows for this state, or null when the state shows none. */
    fun line(): String? = when (this) {
        is Idle -> null
        is Busy -> ChangePasswordTexts.BUSY
        is Mismatch -> ChangePasswordTexts.MISMATCH
        is Held -> ChangePasswordTexts.HELD
        is Done -> ChangePasswordTexts.DONE
        is DoneWithLostResults -> "${ChangePasswordTexts.DONE} ${ChangePasswordTexts.lostResults(lostResults)}"
        is AskingLostResults -> ChangePasswordTexts.lostQuestion(lostResults)
        is LeftUnchanged -> ChangePasswordTexts.NOT_CHANGED
        is Failed -> text
        is WrongCurrent -> ChangePasswordTexts.WRONG_CURRENT
        is SignInAgain -> ChangePasswordTexts.SIGN_IN_AGAIN
    }

    /** A state's own label, which never names a password or carries the typed text. */
    final override fun toString(): String = when (this) {
        is Idle -> "Idle"
        is Busy -> "Busy"
        is Mismatch -> "Mismatch"
        is Held -> "Held"
        is Done -> "Done"
        is DoneWithLostResults -> "DoneWithLostResults"
        is AskingLostResults -> "AskingLostResults"
        is LeftUnchanged -> "LeftUnchanged"
        is Failed -> "Failed"
        is WrongCurrent -> "WrongCurrent"
        is SignInAgain -> "SignInAgain"
    }
}
