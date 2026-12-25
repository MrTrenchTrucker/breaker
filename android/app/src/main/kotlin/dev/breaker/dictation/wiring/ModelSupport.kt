package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.ModelMessages
import dev.breaker.dictation.stt.ondevice.SourceResult
import dev.breaker.dictation.stt.ondevice.applyTo
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The notices a download shows. Each call is made on the main thread. */
interface ModelDownloadNotice {
    /** A download was asked for and its source is being looked for, so nothing can be named yet; [done] or [failed] ends this too. */
    fun looking() {}

    /** A download started; the sentence names the source and the size. */
    fun downloading(sentence: String)

    /** Bytes are arriving; [totalMb] is 0 when the total is not known, and the bar is then indeterminate. */
    fun progress(sentence: String, doneMb: Int, totalMb: Int) {}

    /** The model is installed. */
    fun done()

    /** The download failed; [sentence] says so in plain words. */
    fun failed(sentence: String)
}

/** How a download request ended. */
sealed class DownloadOutcome {
    /** The model [modelId] is installed. */
    data class Done(val modelId: String) : DownloadOutcome()

    /** Nothing was installed; [sentence] says why in plain words. [fromSource] is true when no source could give the model. */
    data class Failed(val sentence: String, val fromSource: Boolean = false) : DownloadOutcome()

    /** A download was already running; this request did nothing. */
    object AlreadyRunning : DownloadOutcome()

    /**
     * The phone is on a metered network (mobile data), so nothing was started: the driver is asked first.
     * Asking again for the same [modelId] goes ahead; [sizeMb] is the size of the download in mebibytes and [mb] the
     * megabytes its ask names.
     */
    data class NeedsConfirm(val modelId: String, val sizeMb: Int, val mb: Int = ModelSentences.mibToMb(sizeMb)) : DownloadOutcome()
}

/**
 * Downloads the speech model the settings select.
 *
 * [requestDownload] is the one entry point: the launcher's button calls it, and so will any later
 * step that offers the download. Only one download runs at a time. The model is the registry entry
 * [lookup] returns for [selectedId]. With [sources] given, its address, checksum and size are looked up on
 * [background] at every request, before anything is named or asked, because upstream can replace the file the
 * registry pins; without, the registry's own are used. The install runs on [background]; the notices and the answer are on [main]. A failed
 * install leaves nothing the speech engine can read (the installer deletes what it wrote), so the
 * same call tries again.
 *
 * Nothing here throws: any failure becomes a [DownloadOutcome.Failed] and a failed notice.
 *
 * Progress reaches the notice on the main thread. Nothing is posted after the answer: a token for the
 * download is cleared first when it ends, and a progress post that runs later finds no matching token.
 */
class ModelDownloader(
    private val installer: ModelInstallPort,
    private val selectedId: () -> String,
    private val lookup: (String) -> ModelEntry? = ModelRegistry::byId,
    private val background: Background,
    private val main: MainPost,
    private val notice: ModelDownloadNotice,
    private val metered: () -> Boolean = { true }, // no reading counts as metered: ask first
    private val askOnMetered: Boolean = true, // false: a metered reading only refuses and never keeps a yes
    private val sources: ModelSources? = null, // null: the registry entry is fetched as it stands
) {
    private val running = AtomicBoolean(false)
    private val active = AtomicReference<Any?>(null)

    /**
     * Starts the download of the selected model, from the main thread, and returns at once.
     *
     * [onFinished] is called on the main thread with how the request ended: [DownloadOutcome.Done] or
     * [DownloadOutcome.Failed] when the install is over, or [DownloadOutcome.AlreadyRunning] at once
     * when a download is already running.
     */
    fun requestDownload(onFinished: (DownloadOutcome) -> Unit = {}) {
        start(null, false, onFinished)
    }

    /**
     * Starts the download of the model [id], from the main thread, and returns at once. It answers as
     * [requestDownload] does, and it is refused in the same way while another download runs.
     */
    fun requestDownload(id: String, onFinished: (DownloadOutcome) -> Unit = {}) {
        start(id, false, onFinished)
    }

    /**
     * Starts the download of the model [id] as the form above does; with [allowMetered] true it goes ahead on
     * a metered network without asking first (for a caller that has asked the driver itself), and the installer is
     * told so for this one install.
     */
    fun requestDownload(id: String, allowMetered: Boolean, onFinished: (DownloadOutcome) -> Unit = {}) {
        start(id, allowMetered, onFinished)
    }

    /** The id of the model being downloaded now, or null when no download runs; a read that starts nothing. */
    fun downloadingId(): String? = (active.get() as? Download)?.id

    /** A request for the model [id]; [yes] when it answers the ask on mobile data for that model. */
    private class Download(val id: String, val yes: Boolean)

    /** The model the driver was asked about on mobile data; when the next request is for it, that is the yes. */
    private val asked = AtomicReference<String?>(null)

    private fun start(id: String?, allowMetered: Boolean, onFinished: (DownloadOutcome) -> Unit) {
        if (!running.compareAndSet(false, true)) {
            tell(onFinished, DownloadOutcome.AlreadyRunning)
            return
        }
        val wanted = try { id ?: selectedId() } catch (e: Exception) { "" }
        // The yes is an answer to the ask that stands on the screen. This press spends it, whichever model it is for.
        val yes = asked.getAndSet(null) == wanted && (sources == null || sources.refusalFor(wanted) != null)
        val token = Download(wanted, yes)
        active.set(token)
        val entry = try {
            lookup(token.id)
        } catch (e: Exception) {
            null
        }
        if (entry == null) {
            finish(DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED), onFinished)
            return
        }
        if (sources == null) {
            begin(entry, null, allowMetered, token, onFinished)
            return
        }
        // A downloader that never asks makes no request at all on mobile data, not even the one for the source.
        if (!askOnMetered && !allowMetered && meteredNow()) {
            stopOnMetered(entry, null, token, onFinished)
            return
        }
        sources.asked(entry.id)
        try {
            notice.looking()
            background.submit { resolveAndBegin(sources, entry, allowMetered, token, onFinished) }
        } catch (e: Exception) {
            finish(DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED), onFinished)
        }
    }

    /** Asks where [entry] comes from, on the background, and goes on from the answer on the main thread. */
    private fun resolveAndBegin(sources: ModelSources, entry: ModelEntry, allowMetered: Boolean, token: Download, onFinished: (DownloadOutcome) -> Unit) {
        val answer = try {
            sources.resolve(entry)
        } catch (e: Exception) {
            null
        }
        try {
            main.post {
                when (answer) {
                    null -> finish(DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED), onFinished)
                    is SourceResult.Refused ->
                        finish(DownloadOutcome.Failed(ModelMessages.sourceRefused(answer.reason, answer.waitMinutes), fromSource = true), onFinished)
                    is SourceResult.Resolved -> begin(answer.pin.applyTo(entry), answer, allowMetered, token, onFinished)
                }
            }
        } catch (e: Exception) {
            sources.ended(false)
            active.set(null)
            running.set(false)
        }
    }

    /**
     * The mobile-data rule for [entry], then its install on the background. [from] is the source that was found and
     * [entry] already holds its address, checksum and size; null means the source was not asked. Main thread only.
     */
    private fun begin(entry: ModelEntry, from: SourceResult.Resolved?, allowMetered: Boolean, token: Download, onFinished: (DownloadOutcome) -> Unit) {
        if (!allowMetered && meteredNow() && (!askOnMetered || !token.yes)) {
            stopOnMetered(entry, from, token, onFinished)
            return
        }
        try {
            if (from != null) sources?.started(entry.id, from)
            notice.downloading(from?.let { ModelSentences.downloadingFrom(it.pin.source, ModelSentences.askMb(it.pin.sizeBytes)) } ?: ModelSentences.downloadingFor(entry.sizeMb))
            background.submit { installAndReport(entry, allowMetered, token, onFinished) }
        } catch (e: Exception) {
            finish(DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED), onFinished)
        }
    }

    /** Ends a request on mobile data: nothing starts, and a downloader that asks shows the ask and keeps it. */
    private fun stopOnMetered(entry: ModelEntry, from: SourceResult.Resolved?, token: Download, onFinished: (DownloadOutcome) -> Unit) {
        val mb = if (from != null) ModelSentences.askMb(from.pin.sizeBytes) else ModelSentences.mibToMb(entry.sizeMb)
        if (askOnMetered) asked.set(token.id)
        sources?.ended(false, ModelSentences.meteredForMb(mb))
        active.set(null)
        running.set(false)
        // A screen that was told of the search is told of its end, also by a downloader that never asks.
        if (askOnMetered || from != null) try {
            notice.failed(ModelSentences.meteredForMb(mb))
        } catch (e: Exception) {
            // The notice could not be shown; the answer is still given.
        }
        tell(onFinished, DownloadOutcome.NeedsConfirm(token.id, entry.sizeMb, mb))
    }

    /** Whether the phone is on a metered network now; a reading that fails counts as metered. */
    private fun meteredNow(): Boolean =
        try {
            metered()
        } catch (e: Exception) {
            true
        }

    private fun installAndReport(entry: ModelEntry, allowMetered: Boolean, token: Any, onFinished: (DownloadOutcome) -> Unit) {
        val outcome = try {
            when (val installed = installer.install(entry, allowMetered) { received, total -> postProgress(token, received, total) }) {
                is InstallOutcome.Installed -> DownloadOutcome.Done(entry.id)
                is InstallOutcome.NoSpace -> DownloadOutcome.Failed(ModelSentences.DOWNLOAD_NO_SPACE)
                is InstallOutcome.Refused -> when (installed.refusal) {
                    ModelInstaller.Refusal.EXTRACT_FAILED -> DownloadOutcome.Failed(ModelMessages.UNPACK_FAILED)
                    // The installer's sentence names the source and the minutes to wait.
                    ModelInstaller.Refusal.SOURCE_BUSY -> DownloadOutcome.Failed(installed.reason, fromSource = true)
                    else -> DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED)
                }
            }
        } catch (e: Exception) {
            DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED)
        }
        try {
            main.post { finish(outcome, onFinished) }
        } catch (e: Exception) {
            sources?.ended(outcome is DownloadOutcome.Done)
            active.set(null)
            running.set(false)
        }
    }

    private fun postProgress(token: Any, received: Long, total: Long) {
        try {
            main.post { if (active.get() === token) deliverProgress(received, total) }
        } catch (e: Exception) {
            // Best effort: a progress line that cannot be posted is skipped; the download goes on.
        }
    }

    private fun deliverProgress(received: Long, total: Long) {
        try {
            val done = ModelSentences.doneMb(received)
            when {
                total > 0 && received >= total -> notice.progress(ModelSentences.CHECKING, 0, 0)
                total > 0 -> notice.progress(ModelSentences.progressFor(done, ModelSentences.totalMb(total)), done, ModelSentences.totalMb(total))
                else -> notice.progress(ModelSentences.progressUnknownFor(done), done, 0)
            }
        } catch (e: Exception) {
            // The notice could not be shown; the download goes on.
        }
    }

    private fun finish(outcome: DownloadOutcome, onFinished: (DownloadOutcome) -> Unit) {
        active.set(null)
        running.set(false)
        sources?.ended(outcome is DownloadOutcome.Done, (outcome as? DownloadOutcome.Failed)?.sentence)
        // A finished install is answered first, so the model it installed is saved as the model in use before
        // the done notice makes the screen read it again. A failure is answered after its notice, as before.
        val answerFirst = outcome is DownloadOutcome.Done
        if (answerFirst) tell(onFinished, outcome)
        try {
            when (outcome) {
                is DownloadOutcome.Done -> notice.done()
                is DownloadOutcome.Failed -> notice.failed(outcome.sentence)
                DownloadOutcome.AlreadyRunning, is DownloadOutcome.NeedsConfirm -> Unit
            }
        } catch (e: Exception) {
            // The notice could not be shown; the answer is still given.
        }
        if (!answerFirst) tell(onFinished, outcome)
    }

    private fun tell(onFinished: (DownloadOutcome) -> Unit, outcome: DownloadOutcome) {
        try {
            onFinished(outcome)
        } catch (e: Exception) {
            // The caller's own callback failed; the download state is unchanged.
        }
    }
}
