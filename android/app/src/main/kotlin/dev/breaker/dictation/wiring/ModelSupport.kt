package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.ModelInstaller
import dev.breaker.dictation.stt.ondevice.ModelMessages
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import kotlin.math.roundToInt
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The plain sentences about the speech model. */
object ModelSentences {
    /** Shown when dictation starts and the speech model is not on the phone. */
    const val NO_MODEL: String = "Download the speech model in Breaker first."

    /** Shown when dictation starts in Server mode and no server address is set. */
    const val NO_SERVER_ADDRESS: String = "Set your server address in Breaker first."

    /** Added to a failed take's line in Auto mode when there is no phone model to take over. */
    const val NO_PHONE_MODEL_HINT: String = "There is no phone model to take over."

    /** A failed Auto take whose server was out of reach, with no phone model. */
    const val SERVER_AND_PHONE_OUT: String = "The server is out of reach and there is no phone model."

    /** Shown while the speech model is being downloaded. */
    private const val DOWNLOADING_TEMPLATE: String = "Downloading the speech model from GitHub ({size} MB)..."

    /** The downloading sentence for a model of [sizeMb] mebibytes, with the size Android shows. */
    fun downloadingFor(sizeMb: Int): String = DOWNLOADING_TEMPLATE.replace("{size}", mibToMb(sizeMb).toString())

    /** The size in decimal megabytes Android shows, from the registry's mebibytes. */
    fun mibToMb(sizeMb: Int): Int = (sizeMb * 1.048576).roundToInt()

    /** Asked on a metered network (mobile data) before a download starts; the placeholder is megabytes. */
    private const val METERED_TEMPLATE: String = "You are on mobile data. Tap Download again to use {size} MB."

    /** The mobile-data ask for a model of [sizeMb] mebibytes, with the size Android shows. */
    fun meteredFor(sizeMb: Int): String = METERED_TEMPLATE.replace("{size}", mibToMb(sizeMb).toString())

    /** Shown when the speech model could not be downloaded; the download button in Breaker tries again. */
    const val DOWNLOAD_FAILED: String = "Could not download the speech model. Open Breaker to retry."

    /** Shown when the phone has too little free space for the speech model; the download button in Breaker tries again once space is free. */
    const val DOWNLOAD_NO_SPACE: String = "Not enough free space for the speech model. Free up some space."

    /** Shown once every byte of the speech model is in, while the archive is checked. */
    const val CHECKING: String = "Checking the speech model."

    /** Progress while the speech model downloads and its total is known; the placeholders are megabytes. */
    private const val PROGRESS_TEMPLATE: String = "Downloading the speech model: {done} of {total} MB."

    /** Progress while the speech model downloads and its total is not known; the placeholder is megabytes so far. */
    private const val PROGRESS_UNKNOWN_TEMPLATE: String = "Downloading the speech model: {done} MB so far."

    /** The progress sentence for [doneMb] of [totalMb] megabytes. */
    fun progressFor(doneMb: Int, totalMb: Int): String =
        PROGRESS_TEMPLATE.replace("{done}", doneMb.toString()).replace("{total}", totalMb.toString())

    /** The progress sentence for [doneMb] megabytes when the total is not known. */
    fun progressUnknownFor(doneMb: Int): String = PROGRESS_UNKNOWN_TEMPLATE.replace("{done}", doneMb.toString())

    /** Whole megabytes received; any part of a megabyte is dropped. MB means 1,000,000 bytes, the unit Android shows. */
    fun doneMb(bytes: Long): Int = (bytes / 1_000_000L).toInt()

    /** The total in megabytes, to the nearest whole megabyte. MB means 1,000,000 bytes, the unit Android shows. */
    fun totalMb(bytes: Long): Int = ((bytes + 500_000L) / 1_000_000L).toInt()
}

/** The notices a download shows. Each call is made on the main thread. */
interface ModelDownloadNotice {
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

    /** Nothing was installed; [sentence] says why in plain words. */
    data class Failed(val sentence: String) : DownloadOutcome()

    /** A download was already running; this request did nothing. */
    object AlreadyRunning : DownloadOutcome()

    /**
     * The phone is on a metered network (mobile data), so nothing was started: the driver is asked first.
     * Asking again for the same [modelId] goes ahead; [sizeMb] is the registry size in mebibytes.
     */
    data class NeedsConfirm(val modelId: String, val sizeMb: Int) : DownloadOutcome()
}

/**
 * Downloads the speech model the settings select.
 *
 * [requestDownload] is the one entry point: the launcher's button calls it, and so will any later
 * step that offers the download. Only one download runs at a time. The model, its address and its
 * checksum come from the registry entry [lookup] returns for [selectedId]; nothing is written
 * here. The install runs on [background]; the notices and the answer are on [main]. A failed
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

    private class Download(val id: String)

    /** The model the driver was asked about on mobile data; a second request for it is the yes. Spent when a download starts. */
    private val asked = AtomicReference<String?>(null)

    private fun start(id: String?, allowMetered: Boolean, onFinished: (DownloadOutcome) -> Unit) {
        if (!running.compareAndSet(false, true)) {
            tell(onFinished, DownloadOutcome.AlreadyRunning)
            return
        }
        val token = Download(try { id ?: selectedId() } catch (e: Exception) { "" })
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
        if (!allowMetered && meteredNow() && (!askOnMetered || asked.getAndSet(null) != token.id)) {
            if (askOnMetered) asked.set(token.id)
            active.set(null)
            running.set(false)
            if (askOnMetered) try {
                notice.failed(ModelSentences.meteredFor(entry.sizeMb))
            } catch (e: Exception) {
                // The notice could not be shown; the answer is still given.
            }
            tell(onFinished, DownloadOutcome.NeedsConfirm(token.id, entry.sizeMb))
            return
        }
        asked.set(null)
        try {
            notice.downloading(ModelSentences.downloadingFor(entry.sizeMb))
            background.submit { installAndReport(entry, allowMetered, token, onFinished) }
        } catch (e: Exception) {
            finish(DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED), onFinished)
        }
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
                is InstallOutcome.Refused ->
                    DownloadOutcome.Failed(
                        if (installed.refusal == ModelInstaller.Refusal.EXTRACT_FAILED) ModelMessages.UNPACK_FAILED else ModelSentences.DOWNLOAD_FAILED
                    )
            }
        } catch (e: Exception) {
            DownloadOutcome.Failed(ModelSentences.DOWNLOAD_FAILED)
        }
        try {
            main.post { finish(outcome, onFinished) }
        } catch (e: Exception) {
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
