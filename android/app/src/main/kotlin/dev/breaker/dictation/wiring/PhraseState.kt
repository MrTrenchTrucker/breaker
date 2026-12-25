package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.ui.DownloadControl
import java.lang.ref.WeakReference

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

/** How far the running keyword download is, as the settings view was last told. */
private sealed class PhraseBarState {
    /** [doneMb] of [totalMb] megabytes are in; a [totalMb] of 0 is a total that is not known. */
    data class Amount(val doneMb: Int, val totalMb: Int) : PhraseBarState()

    /** Every byte is in and the archive is being checked. */
    object Checking : PhraseBarState()
}

/**
 * The voice phrases for the screens: their state, the press on Download phrases, and the quiet start each time the
 * app is opened. [downloader] is the keyword downloader; [quietStart] is the automatic start, which asks for the
 * switch, the network and the model itself; [onDone] is called after a pressed download that ends Done.
 *
 * The settings view is held weakly and drawn again by [redraw]; the owner of the downloader posts that call when a
 * keyword download begins or ends. It is also the [KeywordBar] of that downloader: each report goes on to the settings
 * view, and the last one is kept until the download ends, for a view that is made while it runs. A view that throws
 * stops nothing.
 *
 * Only a press is answered with words. When no source could give the model, the view gets the reason; a quiet download
 * ends without a word, and so does every other failure, because its sentence is about the speech model. Main thread
 * only.
 */
internal class VoicePhrases(
    private val downloader: ModelDownloader,
    private val installed: () -> Boolean,
    private val trained: () -> Boolean,
    private val metered: () -> Boolean,
    private val quietStart: () -> Unit,
    private val onDone: () -> Unit,
) : KeywordBar {
    private val screen = HomeRedraw()

    /** The view [screen] draws again, for the calls that move its bar; weak as well, so a closed screen is not kept. */
    private var shown: WeakReference<DownloadControl>? = null

    /** The last report of the running download; null when there is none to show. */
    private var last: PhraseBarState? = null

    /** The state now, read again on every call. */
    fun state(): Int = phraseStateOf(installed, trained, { downloader.downloadingId() == KEYWORD_MODEL_ID }, metered)

    /**
     * The press on Download phrases. It is the driver's yes, so the download starts at once and runs to its end on a
     * metered network too. The yes is spent on this one download: nothing is kept for a later start. [onFinished] gets
     * the answer after the screen and [onDone] did.
     */
    fun download(onFinished: (DownloadOutcome) -> Unit = {}) {
        tellView { it.phrasesRefused(null) }
        val pressed = thenOnDone(::showRefusal) { onDone() }
        downloader.requestDownload(KEYWORD_MODEL_ID, true) { outcome ->
            try {
                pressed(outcome)
            } finally {
                onFinished(outcome)
            }
        }
    }

    private fun showRefusal(outcome: DownloadOutcome) {
        if (outcome is DownloadOutcome.Failed && outcome.fromSource) tellView { it.phrasesRefused(outcome.sentence) }
    }

    /** The app was opened: missing phrases start their quiet download, which never uses a metered network. */
    fun onAppOpened() = quietStart()

    /**
     * Gives [view] the state, the size and the press, and keeps it as the screen to draw again; a view that draws no
     * download is left alone. A view made while a download runs is told how far it is.
     */
    fun showOn(view: Any) {
        val control = view as? DownloadControl ?: return
        screen.attach(control) { it.refresh() }
        shown = WeakReference(control)
        control.showPhrases({ state() }, phraseSizeMb()) { download() }
        last?.let { moveBar(it) }
    }

    override fun progress(doneMb: Int, totalMb: Int) = report(PhraseBarState.Amount(doneMb, totalMb))

    override fun checking() = report(PhraseBarState.Checking)

    override fun stopped() {
        last = null
        tellView { it.phrasesStopped() }
        // A quiet download that installed the model answers an earlier press too.
        if (readOr(false, installed)) tellView { it.phrasesRefused(null) }
    }

    private fun report(state: PhraseBarState) {
        last = state
        moveBar(state)
    }

    private fun moveBar(state: PhraseBarState) = tellView {
        when (state) {
            is PhraseBarState.Amount -> it.phrasesProgress(state.doneMb, state.totalMb)
            PhraseBarState.Checking -> it.phrasesChecking()
        }
    }

    /** Runs [call] on the settings view; nothing happens when there is none. */
    private fun tellView(call: (DownloadControl) -> Unit) {
        val control = shown?.get() ?: return
        try {
            call(control)
        } catch (e: Exception) {
            // The view could not draw it; the download goes on.
        }
    }

    /** Draws the settings view again; nothing happens when there is none. */
    fun redraw() = screen.redraw()
}
