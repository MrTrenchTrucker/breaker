package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.ui.DownloadControl

/**
 * Forwards download notices to the system notifications AND an optional in-app listener.
 *
 * The in-app listener is set by the activity in onResume and cleared in onPause,
 * so a closed screen is never held. The download goes on without a screen, so a new listener is told at once
 * where a running download stands, and an end that no screen heard is told to the next one, once. The system notifications always fire, but for [looking]: there is no
 * sentence yet, so only the open screen moves.
 */
class ForwardingDownloadNotice(
    private val notifications: ModelDownloadNotice,
) : ModelDownloadNotice {
    /** Always there. The type is nullable because the pinned form of [progress] is a safe call. */
    private val listener: OpenScreen? = OpenScreen()

    /** The screen that is open now, or null. Main thread only, like every call here. */
    fun setListener(newListener: ModelDownloadNotice?) {
        listener?.open(newListener)
    }

    /**
     * Moves the bar of [view], a view made anew while the app is open, to where a running download stands. The view does
     * not become the listener, and an end that no screen heard stays kept. A view with no download is left alone.
     */
    fun showOn(view: Any) {
        if (view is DownloadControl) listener?.show(DownloadBar(view))
    }

    override fun looking() {
        listener?.looking()
    }

    override fun downloading(sentence: String) {
        notifications.downloading(sentence)
        listener?.downloading(sentence)
    }

    override fun progress(sentence: String, doneMb: Int, totalMb: Int) {
        notifications.progress(sentence, doneMb, totalMb)
        listener?.progress(sentence, doneMb, totalMb)
    }

    override fun done() {
        notifications.done()
        listener?.done()
    }

    override fun failed(sentence: String) {
        notifications.failed(sentence)
        listener?.failed(sentence)
    }
}

/** Passes each call to the screen that is open and keeps what the next one has to be told. A screen that throws stops nothing. */
private class OpenScreen : ModelDownloadNotice {
    private class Kept(val ended: Boolean, val call: (ModelDownloadNotice) -> Unit)

    private var screen: ModelDownloadNotice? = null

    /** Where the running download stands, or an end that no screen heard. Each new call takes its place. */
    private var kept: Kept? = null

    fun open(newScreen: ModelDownloadNotice?) {
        screen = newScreen
        val missed = kept
        if (newScreen == null || missed == null) return
        if (missed.ended) kept = null
        tell(missed.call)
    }

    fun show(view: ModelDownloadNotice) {
        val now = kept ?: return
        if (!now.ended) tell(view, now.call)
    }

    override fun looking() = running { it.looking() }
    override fun downloading(sentence: String) = running { it.downloading(sentence) }
    override fun progress(sentence: String, doneMb: Int, totalMb: Int) = running { it.progress(sentence, doneMb, totalMb) }
    override fun done() = over { it.done() }
    override fun failed(sentence: String) = over { it.failed(sentence) }

    private fun running(call: (ModelDownloadNotice) -> Unit) {
        kept = Kept(false, call)
        tell(call)
    }

    private fun over(call: (ModelDownloadNotice) -> Unit) {
        kept = if (screen == null) Kept(true, call) else null
        tell(call)
    }

    private fun tell(call: (ModelDownloadNotice) -> Unit) {
        screen?.let { tell(it, call) }
    }

    private fun tell(to: ModelDownloadNotice, call: (ModelDownloadNotice) -> Unit) {
        try {
            call(to)
        } catch (e: Exception) {
            // The screen could not be drawn; the download goes on.
        }
    }
}

/** The bar of [control] as a notice; its words are the screen's own, read again at each drawing. */
private class DownloadBar(private val control: DownloadControl) : ModelDownloadNotice {
    override fun looking() = control.downloadProgress(0, 0)
    override fun downloading(sentence: String) = control.downloadProgress(0, 0)
    override fun progress(sentence: String, doneMb: Int, totalMb: Int) =
        if (sentence == ModelSentences.CHECKING) control.downloadChecking() else control.downloadProgress(doneMb, totalMb)
    override fun done() = control.downloadStopped()
    override fun failed(sentence: String) = control.downloadStopped()
}

/** Gives the settings view [view] the bar of the speech model's download, when one runs. */
internal fun showDownloadOn(app: BreakerApp, view: Any) = app.tileHost.forwardingNotice.showOn(view)
