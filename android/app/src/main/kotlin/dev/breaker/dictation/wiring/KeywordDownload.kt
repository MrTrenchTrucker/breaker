package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.HttpModelFetcher
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The keyword model's registry entry for [id]: the keyword list only, so a speech id never resolves here and
 * the keyword id never resolves as a speech model.
 */
internal fun keywordEntryFor(id: String): ModelEntry? = if (id == KEYWORD_MODEL_ID) ModelRegistry.byKeywordId(id) else null

/** Tells whether the shipped keyword model is installed and unpacked in [store]; a store that throws answers false. */
internal fun keywordModelInstalled(store: LocalModelStore): Boolean =
    try {
        store.isInstalled(KEYWORD_MODEL_ID) && store.isExtracted(KEYWORD_MODEL_ID)
    } catch (e: Exception) {
        false
    }

/**
 * The notice of the keyword download: it shows nothing. The download notices and their sentences belong to the
 * speech model ("Could not download the speech model"), and the keyword download is started by the app, not by
 * a tap, so it has no screen to speak on. A failed keyword download is tried again at the next trigger.
 */
internal object QuietDownloadNotice : ModelDownloadNotice {
    override fun downloading(sentence: String) {}
    override fun done() {}
    override fun failed(sentence: String) {}
}

/**
 * The downloader of the keyword model: the speech model's [ModelDownloader] over the keyword list, with the quiet
 * notice. The app gives it the same serial [background] as the speech downloader, so the two installs into the
 * one store never run at the same time (an install may sweep the staging folder), and it gives it the same
 * [metered] reader. It never asks on mobile data and never remembers a refusal as a yes (`askOnMetered` is
 * false), and its fetch stops when the network turns metered while it runs ([cancelOnMetered]; the fetcher
 * keeps the partial file, so the next trigger on an unmetered network goes on from it).
 */
internal fun keywordDownloaderFor(
    store: LocalModelStore,
    background: Background,
    main: MainPost,
    metered: () -> Boolean,
): ModelDownloader =
    keywordDownloaderFor(modelInstallPortFor(store, HttpModelFetcher(cancelled = cancelOnMetered(metered))), background, main, metered)

/** The same over an [installer] given by the caller; a test hands in a fake one. */
internal fun keywordDownloaderFor(
    installer: ModelInstallPort,
    background: Background,
    main: MainPost,
    metered: () -> Boolean,
): ModelDownloader = ModelDownloader(
    installer = installer,
    selectedId = { KEYWORD_MODEL_ID },
    lookup = ::keywordEntryFor,
    background = background,
    main = main,
    notice = QuietDownloadNotice,
    metered = metered,
    askOnMetered = false,
)

/** The stop signal of the keyword fetch: true when the network is metered now; a reading that throws counts as metered. */
internal fun cancelOnMetered(metered: () -> Boolean): () -> Boolean = {
    try {
        metered()
    } catch (e: Exception) {
        true
    }
}

/** Runs [start] only while Voice control is on; a reading that throws counts as off, and a [start] that throws is not passed on. */
internal fun whenVoiceControlOn(enabled: () -> Boolean, start: () -> Unit) {
    try {
        if (enabled()) start()
    } catch (e: Exception) {
        // An unreadable switch counts as off; a start that failed is tried again at the next trigger.
    }
}

/**
 * Starts the download of the keyword model by itself, with no tap: when Breaker is armed and after a speech model
 * download ends Done, and only while Voice control is on (the host asks [whenVoiceControlOn] first). [maybeStart] runs on the main thread and does nothing when the model is [installed], when
 * the phone is on a [metered] network (a reading that throws counts as metered), or while a request it made has
 * not been answered yet. A download the driver did not ask for never uses mobile data: on mobile data nothing is
 * asked and nothing starts, and the next trigger on an unmetered network downloads it. A failure is answered like
 * any other outcome, so the next trigger tries again. Nothing here throws.
 *
 * The network is read once here and once more by the downloader; the downloader refuses on mobile data without
 * keeping a yes, and the fetch stops if the network turns metered while it runs ([cancelOnMetered]).
 */
internal class KeywordAutoDownload(
    private val installed: () -> Boolean,
    private val metered: () -> Boolean,
    private val request: (onFinished: (DownloadOutcome) -> Unit) -> Unit,
) {
    private val pending = AtomicBoolean(false)

    /** Starts the keyword download when it is missing, the network is not metered and no request of this class is open. */
    fun maybeStart() {
        if (answers(installed, true) || answers(metered, true)) return
        if (!pending.compareAndSet(false, true)) return
        try {
            request { pending.set(false) }
        } catch (e: Exception) {
            pending.set(false)
        }
    }

    /** The answer of [reading], or [onFailure] when it throws. */
    private fun answers(reading: () -> Boolean, onFailure: Boolean): Boolean =
        try {
            reading()
        } catch (e: Exception) {
            onFailure
        }
}

/** [onFinished], followed by [then] when the outcome is Done; a failing [onFinished] does not stop [then]. */
internal fun thenOnDone(onFinished: (DownloadOutcome) -> Unit, then: () -> Unit): (DownloadOutcome) -> Unit = { outcome ->
    try {
        onFinished(outcome)
    } finally {
        if (outcome is DownloadOutcome.Done) then()
    }
}
