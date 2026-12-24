package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.controls.ControlTexts
import dev.breaker.dictation.ui.screen.history.HistoryTexts
import dev.breaker.dictation.ui.screen.onboarding.SetupTexts
import dev.breaker.dictation.ui.screen.settings.SettingsScreen

/**
 * The words the home screen shows, in plain ASCII.
 *
 * Every sentence the user reads on that screen is one of these. The only other
 * text drawn is the time of a row, which is written by the phone's own formatter,
 * and the transcriptions themselves.
 */
internal object HomeTexts {

    /** The lettering over the big mic. */
    const val TAP_TO_TALK = "Tap to talk"

    /** The line the two menu items without a screen answer. */
    const val MENU_NOT_BUILT = "Not available yet."

    /** The model row's not-ready value. */
    const val STATUS_MODEL_MISSING = "Not downloaded"

    /** The server row's word while no server is set. */
    const val STATUS_NOT_SET = "Not set"

    /** The server row's word when it cannot be reached. */
    const val STATUS_NOT_AVAILABLE = "Not available"

    val BUTTON_SHOW_ALL: String get() = HistoryTexts.BUTTON_SHOW_ALL
    val BUTTON_HIDE: String get() = HistoryTexts.BUTTON_HIDE

    const val MENU_HOW_IT_WORKS = "How it works" // home_menu_how_it_works
    const val MENU_ABOUT = "About" // home_menu_about
    const val MENU_BUTTON = "Menu" // home_menu_button
    const val TAP_HINT = "Your words go straight to the clipboard." // home_tap_hint
    const val LAST_TRANSCRIPT = "Last transcript" // home_last_transcript
    const val LOGO = "Breaker" // home_logo
    const val STATUS_LAST_DICTATION = "Last dictation" // home_last_dictation

    val MENU_HISTORY: String get() = HistoryTexts.TITLE
    val MENU_SETTINGS: String get() = SettingsScreen.TITLE
    val BUTTON_COPY: String get() = HistoryTexts.BUTTON_COPY
    val EMPTY_BOX: String get() = HistoryTexts.EMPTY
    val TAG_SERVER: String get() = HistoryTexts.TAG_SERVER
    val HEADING_MODEL: String get() = SetupTexts.HEADING_MODEL
    val SWITCH_ON: String get() = SetupTexts.SWITCH_ON_STATE
    val SWITCH_OFF: String get() = SetupTexts.SWITCH_OFF_STATE
    val STATUS_MODEL_READY: String get() = ControlTexts.BADGE_READY

    /** The cancel action on the recording mic. */
    const val CANCEL = "Cancel"

    /** The done action on the recording mic. */
    const val DONE = "Done"

    /** The label of the drawer row that starts signing out. Shown while a session is live or an account is stored. */
    const val SIGN_OUT = "Sign out"

    /** The confirm question the row taps shows before signing out. */
    const val SIGN_OUT_ASK = "Sign out of this phone?"

    /** The first sentence of the note the confirm block shows under the question; [signOutNote] adds the rest. */
    const val SIGN_OUT_NOTE = "Your history stays on this phone."

    /** What a sign-out means for the one take that is not on the server. */
    const val WAITING_ONE = "1 dictation is not on the server. It stays on this phone and is sent when you sign in again. " +
        "If another person signs in on this phone, it is deleted."

    /** What a sign-out means for several takes that are not on the server; the count is put before it. */
    const val WAITING_MANY = "dictations are not on the server. They stay on this phone and are sent when you sign in again. " +
        "If another person signs in on this phone, they are deleted."

    /** The first sentence of the note on a phone that does not know whose data it holds, in place of [SIGN_OUT_NOTE]. */
    const val UNOWNED_HISTORY = "Your history stays on this phone until the next sign-in, which deletes it."

    /** What a sign-out means for the one take on a phone that does not know whose it is. */
    const val UNOWNED_ONE = "1 dictation is not on the server. This phone does not know whose it is, so it is deleted with the sign-out."

    /** What a sign-out means for several takes of a person the phone does not know; the count is put before it. */
    const val UNOWNED_MANY = "dictations are not on the server. This phone does not know whose they are, so they are deleted with the sign-out."

    /** The end of the note while a recording waits for another try. */
    const val RECORDING_DELETED = "The recording that waits for another try is deleted."

    /** Follows the reason of a failed take while its recording is kept and the tile offers it. */
    const val TAP_THE_TILE = "Tap the tile to send your last recording again."

    /** Why the server refused one take. */
    const val REFUSED_ONE = "1 dictation could not be sent because the account's password was changed or reset."

    /** Why the server refused several takes; the count is put before it. */
    const val REFUSED_MANY = "dictations could not be sent because the account's password was changed or reset."

    /** The way to send refused takes while the session is live; the take or the takes are named after it. */
    const val RESEND_LIVE = "Sign out, then sign in again, to send"

    /** What Home says about the one take that waits while the session is not live. */
    const val SIGNED_OUT_ONE = "1 dictation waits on this phone. Sign in under Settings to send it."

    /** What Home says about several takes that wait while the session is not live; the count is put before it. */
    const val SIGNED_OUT_MANY = "dictations wait on this phone. Sign in under Settings to send them."

    /**
     * The confirm note for [waitingTakes] takes that are not on the server; a negative count is none. With a number of
     * [unownedTakes], 0 included, the phone does not know whose data it holds: the sign-out deletes those takes and the
     * next sign-in the history, so the note says both in place of the sentences about staying.
     */
    fun signOutNote(waitingTakes: Int, recordingKept: Boolean, unownedTakes: Int? = null): String = listOfNotNull(
        if (unownedTakes == null) SIGN_OUT_NOTE else UNOWNED_HISTORY,
        if (unownedTakes == null) waitingSentence(waitingTakes) else unownedSentence(unownedTakes),
        if (recordingKept) RECORDING_DELETED else null,
    ).joinToString(" ")

    private fun waitingSentence(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> WAITING_ONE
        else -> "$count $WAITING_MANY"
    }

    private fun unownedSentence(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> UNOWNED_ONE
        else -> "$count $UNOWNED_MANY"
    }

    /**
     * The line of a live session about [refusedTakes] takes the server refused, or null for none; a negative
     * count is none.
     */
    fun refusedLine(refusedTakes: Int): String? {
        if (refusedTakes <= 0) return null
        val one = refusedTakes == 1
        val reason = if (one) REFUSED_ONE else "$refusedTakes $REFUSED_MANY"
        return "$reason $RESEND_LIVE ${if (one) "it" else "them"}."
    }

    /**
     * The line of a session that is not live about [waitingTakes] takes that are not on the server, or null for
     * none; a negative count is none. The refused takes are among them, so this line stands alone.
     */
    fun signedOutLine(waitingTakes: Int): String? = when {
        waitingTakes <= 0 -> null
        waitingTakes == 1 -> SIGNED_OUT_ONE
        else -> "$waitingTakes $SIGNED_OUT_MANY"
    }
}
