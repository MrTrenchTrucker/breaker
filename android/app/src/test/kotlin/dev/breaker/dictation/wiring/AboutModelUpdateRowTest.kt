package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.PinSource
import dev.breaker.dictation.stt.ondevice.ResolvedPin
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model rows of the About screen: when they stand, what a press starts and what the row says after it. */
internal class AboutModelUpdateRowTest {

    /** What the screen was last told, or null before the first call. */
    private data class Rows(val speechMb: Int?, val speechLine: String?, val phrasesMb: Int?, val phrasesLine: String?, val busy: Boolean)

    private class Screen : AboutControl {
        val shown: MutableList<Rows> = ArrayList()
        var pressSpeech: () -> Unit = {}
        var pressPhrases: () -> Unit = {}
        override fun bind(onCheck: () -> Unit, onInstall: () -> Unit) {}
        override fun show(admin: Boolean, updateAvailable: Boolean, installReady: Boolean, checking: Boolean, installing: Boolean, failed: Boolean, upToDate: Boolean) {}
        override fun refresh() {}
        override fun bindModelUpdates(onSpeech: () -> Unit, onPhrases: () -> Unit) {
            pressSpeech = onSpeech
            pressPhrases = onPhrases
        }
        override fun showModelUpdates(speechMb: Int?, speechLine: String?, phrasesMb: Int?, phrasesLine: String?, busy: Boolean) {
            shown.add(Rows(speechMb, speechLine, phrasesMb, phrasesLine, busy))
        }
    }

    private val screen = Screen()
    private val main = ModelQueueMain()
    private val parakeet: ModelEntry = modelEntryFor("parakeet")
    private val phrases: ModelEntry = modelEntryFor(KEYWORD_MODEL_ID)
    private var onPhone: () -> List<Pair<ModelEntry, String>> = { listOf(parakeet to "old-speech", phrases to "old-phrases") }
    private val onServer: MutableMap<String, Long> = mutableMapOf("parakeet" to 498_000_001L, KEYWORD_MODEL_ID to 17_000_000L)
    private val compared: MutableList<String> = ArrayList()
    private val started: MutableList<String> = ArrayList()
    private val answers: MutableList<(DownloadOutcome) -> Unit> = ArrayList()

    private val rows = AboutModelRows(
        control = screen,
        main = main,
        installed = { onPhone() },
        newer = { entry, digest ->
            compared.add("${entry.id}:$digest")
            onServer[entry.id]?.let { size ->
                if (size < 0L) throw IllegalStateException("server broke")
                ResolvedPin("https://box.example/${entry.id}", "ab".repeat(32), size, PinSource.SERVER)
            }
        },
        update = { id, onFinished ->
            started.add(id)
            answers.add(onFinished)
        },
    )

    private fun asked(): Rows {
        rows.attach()
        rows.ask()
        main.runAll()
        return screen.shown.last()
    }

    @Test
    fun `a model with another copy on the server has a row with that copy's size, rounded up`() {
        assertEquals("app: both rows", Rows(499, null, 17, null, false), asked())
        assertEquals("app: each model is compared by its own digest", listOf("parakeet:old-speech", "$KEYWORD_MODEL_ID:old-phrases"), compared)
        assertEquals("app: looking starts no download", emptyList<String>(), started)
    }

    @Test
    fun `a model that is the same, is not on the phone or cannot be asked about has no row`() {
        onServer.remove("parakeet")
        assertEquals("app: the same copy", Rows(null, null, 17, null, false), asked())
        onServer["parakeet"] = -1L
        assertEquals("app: one that breaks does not take the other row away", Rows(null, null, 17, null, false), asked())
        onServer["parakeet"] = 1L
        onPhone = { listOf(parakeet to "old-speech") }
        assertEquals("app: no phrases on the phone", Rows(1, null, null, null, false), asked())
        onPhone = { throw IllegalStateException("store broke") }
        assertEquals("app: a store that cannot be read", Rows(null, null, null, null, false), asked())
    }

    @Test
    fun `a press updates its own model once, with no button meanwhile, and the row goes when it is done`() {
        asked()
        screen.pressSpeech()
        assertEquals("app: the button is gone while it runs", Rows(499, null, 17, null, true), screen.shown.last())
        screen.pressSpeech()
        screen.pressPhrases()
        assertEquals("app: one download", listOf("parakeet"), started)
        answers.removeAt(0)(DownloadOutcome.Done("parakeet"))
        assertEquals("app: only the other row is left", Rows(null, null, 17, null, false), screen.shown.last())
        screen.pressPhrases()
        answers.removeAt(0)(DownloadOutcome.Done(KEYWORD_MODEL_ID))
        assertEquals("app: the phrases have their own download", listOf("parakeet", KEYWORD_MODEL_ID), started)
        assertEquals("app: no row is left", Rows(null, null, null, null, false), screen.shown.last())
        screen.pressSpeech()
        assertEquals("app: a row that is gone starts nothing", 2, started.size)
    }

    @Test
    fun `on mobile data the row asks with its own button's name and the size of the download`() {
        asked()
        screen.pressSpeech()
        answers.removeAt(0)(DownloadOutcome.NeedsConfirm("parakeet", 465, 489))
        assertEquals("app: the ask", Rows(499, "You are on mobile data. Tap Update model again to use 489 MB.", 17, null, false), screen.shown.last())
        screen.pressSpeech()
        assertEquals("app: the second tap goes on, and the ask is gone", Rows(499, null, 17, null, true), screen.shown.last())
        assertEquals("app: two requests", listOf("parakeet", "parakeet"), started)
    }

    @Test
    fun `a failed update keeps the row and says why under it`() {
        asked()
        screen.pressPhrases()
        answers.removeAt(0)(DownloadOutcome.Failed("Your server is busy. Try again in 3 minutes.", fromSource = true))
        assertEquals("app: the sentence stands under its own row", Rows(499, null, 17, "Your server is busy. Try again in 3 minutes.", false), screen.shown.last())
        screen.pressSpeech()
        answers.removeAt(0)(DownloadOutcome.AlreadyRunning)
        assertEquals("app: while another download runs the row stays as it is", Rows(499, null, 17, "Your server is busy. Try again in 3 minutes.", false), screen.shown.last())
    }

    @Test
    fun `nothing is drawn after the screen closed, and an answer during an update does not move its row`() {
        asked()
        screen.pressSpeech()
        val before = screen.shown.size
        onServer.clear()
        rows.ask()
        main.runAll()
        assertEquals("app: a second check waits for the update to end", before, screen.shown.size)
        rows.ask()
        rows.release()
        answers.removeAt(0)(DownloadOutcome.Done("parakeet"))
        main.runAll()
        assertEquals("app: the closed screen is left alone", before, screen.shown.size)
    }

    @Test
    fun `the speech model in use and the voice phrases are compared, each only with a known digest`() {
        val digests = mapOf("small" to "s", "parakeet" to "p", KEYWORD_MODEL_ID to "k")
        fun ids(selected: String, known: Map<String, String>) = comparableModels(selected) { known[it] }.map { (entry, digest) -> entry.id to digest }
        assertEquals("app: the model in use, not every model on the phone", listOf("parakeet" to "p", KEYWORD_MODEL_ID to "k"), ids("parakeet", digests))
        assertEquals("app: a digest that is not known", listOf(KEYWORD_MODEL_ID to "k"), ids("tiny", digests))
        assertEquals("app: an id the registry does not know", listOf(KEYWORD_MODEL_ID to "k"), ids("nothing", digests + ("nothing" to "n")))
        assertEquals("app: nothing is known", emptyList<Pair<String, String>>(), ids("small", emptyMap()))
        assertEquals("app: the registry's entry is handed on", ModelRegistry.PARAKEET, comparableModels("parakeet") { digests[it] }.first().first)
    }

    @Test
    fun `the models are asked about after the app's own answer, also when that check failed`() {
        val order = ArrayList<String>()
        val h = AboutControlWiringTest.Harness()
        val control = object : AboutControl by h.control {
            override fun show(admin: Boolean, updateAvailable: Boolean, installReady: Boolean, checking: Boolean, installing: Boolean, failed: Boolean, upToDate: Boolean) {
                order.add(if (checking) "checking" else if (failed) "failed" else "shown")
            }
        }
        val wiring = AboutControlWiring(control, h.background, h.main, { h.checker }, { true }, h.answers)
        wiring.afterCheck = { order.add("models") }
        wiring.bind()
        assertTrue("app: opening the screen asks nothing", "models" !in order)
        h.checker.throwOn = true
        wiring.onCheck()
        assertEquals("app: the app's answer first", listOf("shown", "checking", "failed", "models"), order)
    }
}
