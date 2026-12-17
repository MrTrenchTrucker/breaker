package dev.breaker.dictation.ui.screen.devices

/*
 * The Devices screen's state. The one text a state carries is the failure line, which is the module's
 * own sentence for a refused sign-out. No state holds a token or a password.
 */

internal sealed class DevicesState {

    /** Nothing is in flight and no line is shown. */
    object Idle : DevicesState()

    /** A sign-out is in flight. */
    object Busy : DevicesState()

    /** One device was signed out. */
    object DoneOne : DevicesState()

    /** Every other device was signed out. */
    object DoneOthers : DevicesState()

    /** A sign-out failed, and [text] is the line to show. */
    data class Failed(val text: String) : DevicesState()

    /** The line the screen shows for this state, or null when the state shows none. */
    fun line(): String? = when (this) {
        is Idle -> null
        is Busy -> DevicesTexts.BUSY
        is DoneOne -> DevicesTexts.DONE_ONE
        is DoneOthers -> DevicesTexts.DONE_OTHERS
        is Failed -> text
    }
}
