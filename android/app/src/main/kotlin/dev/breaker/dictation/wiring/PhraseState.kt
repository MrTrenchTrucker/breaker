package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.ui.DownloadControl

/*
 * The voice phrases as the Settings screen shows them. The phrases are heard by the keyword model, so their state
 * is the state of that model: on the phone, downloading, or missing on a metered or an unmetered network.
 */

/**
 * The state of the voice phrases, one of the PHRASES_ constants of [DownloadControl]. The shipped model ([installed])
 * or a model trained by the person ([trained]) makes them ready; else a running download shows; else they are missing,
 * and on a [metered] network the screen asks before it downloads. A reading that throws counts as not installed, as
 * not trained, as not downloading, and as metered.
 */
internal fun phraseStateOf(
    installed: () -> Boolean,
    trained: () -> Boolean,
    downloading: () -> Boolean,
    metered: () -> Boolean,
): Int = when {
    readOr(false, installed) || readOr(false, trained) -> DownloadControl.PHRASES_READY
    readOr(false, downloading) -> DownloadControl.PHRASES_DOWNLOADING
    readOr(true, metered) -> DownloadControl.PHRASES_ASK
    else -> DownloadControl.PHRASES_MISSING
}

/** The answer of [reading], or [onFailure] when it throws. */
private fun readOr(onFailure: Boolean, reading: () -> Boolean): Boolean =
    try {
        reading()
    } catch (e: Exception) {
        onFailure
    }

/** The download size of the voice phrases in the megabytes the phone shows, from the registry's keyword entry. */
internal fun phraseSizeMb(): Int = ModelSentences.mibToMb(keywordEntryFor(KEYWORD_MODEL_ID)?.sizeMb ?: 0)

/**
 * The voice phrases for the screens: their state, the press on Download phrases, and the quiet start each time the
 * app is opened. [downloader] is the keyword downloader; [quietStart] is the automatic start, which asks for the
 * switch, the network and the model itself; [onDone] is called after a pressed download that ends Done.
 *
 * The settings view is held weakly and drawn again by [redraw]; the owner of the downloader posts that call when a
 * keyword download begins or ends. Main thread only.
 */
internal class VoicePhrases(
    private val downloader: ModelDownloader,
    private val installed: () -> Boolean,
    private val trained: () -> Boolean,
    private val metered: () -> Boolean,
    private val quietStart: () -> Unit,
    private val onDone: () -> Unit,
) {
    private val screen = HomeRedraw()

    /** The state now, read again on every call. */
    fun state(): Int = phraseStateOf(installed, trained, { downloader.downloadingId() == KEYWORD_MODEL_ID }, metered)

    /**
     * The press on Download phrases. It is the driver's yes, so the download starts at once and runs to its end on a
     * metered network too. The yes is spent on this one download: nothing is kept for a later start.
     */
    fun download() {
        downloader.requestDownload(KEYWORD_MODEL_ID, true, thenOnDone({}) { onDone() })
    }

    /** The app was opened: missing phrases start their quiet download, which never uses a metered network. */
    fun onAppOpened() = quietStart()

    /** Gives [view] the state, the size and the press, and keeps it as the screen to draw again; a view that draws no download is left alone. */
    fun showOn(view: Any) {
        val control = view as? DownloadControl ?: return
        screen.attach(control) { it.refresh() }
        control.showPhrases({ state() }, phraseSizeMb()) { download() }
    }

    /** Draws the settings view again; nothing happens when there is none. */
    fun redraw() = screen.redraw()
}
