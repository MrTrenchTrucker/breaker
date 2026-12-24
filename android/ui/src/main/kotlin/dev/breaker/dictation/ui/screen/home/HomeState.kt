package dev.breaker.dictation.ui.screen.home

/**
 * The home screen's plain state, no platform names.
 *
 * The view reads this and draws it; the state holds no colour, no geometry
 * and no word of its own, those live in HomeGeometry and HomeTexts.
 *
 * [lastDictationAt] is the epoch-millis time of the last dictation, formatted
 * by the [TimestampFormat] the screen is given. [opened] is the transcript
 * card's toggle: whether the last-transcript text is shown whole.
 *
 * [serverAddress] is the server address the Server row shows, as the app holds it. A blank address
 * shows the not-set word.
 *
 * [waitingTakes] counts the takes that are not on the server and can be sent, [refusedTakes] the ones
 * the server refused because the account keys changed. [recordingKept] says a recording waits for
 * another try, and [tileOffers] that the tile sends it at a tap.
 *
 * [accountStored] says whether a sign-out has something to clear on the phone, also when the server
 * refuses the session. [unownedTakes] counts the takes a sign-out deletes because the phone does not
 * know whose they are, 0 included; it is null when a sign-out keeps the takes and the history.
 */
internal data class HomeState(
    val switchOn: Boolean = false,
    val modelReady: Boolean = false,
    val serverAddress: String = "",
    val serverReachable: Boolean = false,
    val lastDictationAt: Long? = null,
    val lastTranscript: String? = null,
    val transcriptTime: String? = null,
    val menuOpen: Boolean = false,
    val opened: Boolean = false,
    val notice: String? = null,
    val line: String? = null,
    val recording: Boolean = false,
    val sessionLive: Boolean = true,
    val confirmSignOut: Boolean = false,
    val waitingTakes: Int = 0,
    val refusedTakes: Int = 0,
    val recordingKept: Boolean = false,
    val accountStored: Boolean = false,
    val unownedTakes: Int? = null,
    val tileOffers: Boolean = false,
)
