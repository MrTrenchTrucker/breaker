package dev.breaker.dictation.ui.screen.completereset

/*
 * The complete a reset screen's state. No state here holds the typed reset code or the typed password:
 * the one text a state carries is the failure line, which is the module's own sentence for a refusal.
 */

internal sealed class CompleteResetState {

    /** Nothing is in flight and no line is shown. */
    object Idle : CompleteResetState()

    /** The reset is in flight. */
    object Busy : CompleteResetState()

    /** The two new passwords are not the same; nothing was sent. */
    object Mismatch : CompleteResetState()

    /** The reset is done and the phone is signed in. */
    object Done : CompleteResetState()

    /** The reset failed, and [text] is the line to show. */
    data class Failed(val text: String) : CompleteResetState()

    /** The line the screen shows for this state, or null when the state shows none. */
    fun line(): String? = when (this) {
        is Idle -> null
        is Busy -> CompleteResetTexts.BUSY
        is Mismatch -> CompleteResetTexts.MISMATCH
        is Done -> CompleteResetTexts.DONE
        is Failed -> text
    }

    /** A state's own label, which never names a password or carries the typed text. */
    final override fun toString(): String = when (this) {
        is Idle -> "Idle"
        is Busy -> "Busy"
        is Mismatch -> "Mismatch"
        is Done -> "Done"
        is Failed -> "Failed"
    }
}
