package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry

/**
 * The model rows of the About screen: they stand when the user's server has another copy of an installed model.
 *
 * [ask] runs with the app's own update check, after its answer, on that check's background. It compares the digest of
 * each model in [installed] with the server's copy ([newer]); GitHub is never asked. A press goes through [update],
 * which is the ordinary download, so it asks for its source again and it asks first on mobile data. A press is the yes
 * only on the row that shows the ask: any other row, such as one of an About screen opened anew, [forget]s the ask first.
 *
 * Everything but [ask] runs on the main thread. [release] is called when the screen closes: an answer after that is
 * dropped, and an update that runs goes on.
 */
internal class AboutModelRows(
    private val control: AboutControl,
    private val main: MainPost,
    private val installed: () -> List<Pair<ModelEntry, String>>,
    private val newer: (ModelEntry, String) -> ResolvedPin?,
    private val update: (id: String, onFinished: (DownloadOutcome) -> Unit) -> Unit,
    private val forget: (id: String) -> Unit = {},
) {
    /** A model with another copy on the server: its size in megabytes and what the app says about its update now. */
    private class Offer(val id: String, val mb: Int, var line: String? = null, var asks: Boolean = false)

    private var speech: Offer? = null
    private var phrases: Offer? = null
    private var updating: Boolean = false
    private var released: Boolean = false

    /** Hands the control what the two update buttons call. No row stands before [ask] has found one. */
    fun attach() = control.bindModelUpdates({ press(speech) }, { press(phrases) })

    /** Looks for another copy of each installed model on the server and shows what it found. Blocks: never on the main thread. */
    fun ask() {
        val found = try {
            installed()
        } catch (e: Exception) {
            emptyList()
        }.mapNotNull { (entry, digest) -> offerFor(entry, digest) }
        main.post {
            if (!released && !updating) {
                speech = found.firstOrNull { it.id != KEYWORD_MODEL_ID }
                phrases = found.firstOrNull { it.id == KEYWORD_MODEL_ID }
                show()
            }
        }
    }

    /** The screen closes: nothing is drawn after this. */
    fun release() {
        released = true
    }

    private fun offerFor(entry: ModelEntry, digest: String): Offer? =
        try {
            newer(entry, digest)?.let { Offer(entry.id, ModelSentences.askMb(it.sizeBytes)) }
        } catch (e: Exception) {
            null // a server that cannot be asked has no copy to offer
        }

    private fun press(offer: Offer?) {
        if (offer == null || updating) return
        updating = true
        if (!offer.asks) forget(offer.id)
        offer.asks = false
        offer.line = null
        show()
        update(offer.id) { outcome -> ended(offer, outcome) }
    }

    private fun ended(offer: Offer, outcome: DownloadOutcome) {
        updating = false
        offer.asks = outcome is DownloadOutcome.NeedsConfirm
        when (outcome) {
            is DownloadOutcome.Done -> if (speech === offer) speech = null else phrases = null
            is DownloadOutcome.NeedsConfirm -> offer.line = ModelSentences.meteredUpdateFor(outcome.mb)
            is DownloadOutcome.Failed -> offer.line = outcome.sentence
            DownloadOutcome.AlreadyRunning -> Unit // the row stays, and the next tap tries again
        }
        if (!released) show()
    }

    private fun show() = control.showModelUpdates(speech?.mb, speech?.line, phrases?.mb, phrases?.line, updating)
}

/**
 * The models the About screen compares with the server: the speech model in use ([selectedId]) and the voice phrases,
 * each with the digest of the archive on the phone ([digestOf]). A model with no known digest is left out, because
 * there is nothing to compare it with.
 */
internal fun comparableModels(selectedId: String, digestOf: (String) -> String?): List<Pair<ModelEntry, String>> =
    listOfNotNull(ModelRegistry.byId(selectedId), keywordEntryFor(KEYWORD_MODEL_ID))
        .mapNotNull { entry -> digestOf(entry.id)?.let { entry to it } }
