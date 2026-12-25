package dev.breaker.dictation.ui.screen

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.screen.firstrun.DownloadPhase
import dev.breaker.dictation.ui.screen.firstrun.FirstRunController
import dev.breaker.dictation.ui.screen.onboarding.FirstRunModel
import dev.breaker.dictation.ui.screen.onboarding.PlatformStatus
import dev.breaker.dictation.ui.screen.onboarding.SetupIntentHandler
import dev.breaker.dictation.ui.screen.onboarding.SetupScreen
import dev.breaker.dictation.ui.screen.settings.ModelRowItem
import dev.breaker.dictation.ui.screen.settings.modelRefusalLine
import dev.breaker.dictation.ui.screen.settings.modelRowsBlock
import dev.breaker.dictation.ui.testing.FakeBreakerSwitch
import dev.breaker.dictation.ui.testing.FakeSetupPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ask on mobile data on a screen that is built anew: after the app was left, or after a turn of the phone. The app
 * takes the next press as the yes while it keeps the ask, so the person has to see the ask, or the press would load
 * hundreds of megabytes without a question. Read here is what the page draws, not what the app keeps.
 */
class AskStandsTest {
    private val ask = "You are on mobile data. Tap Download again to use 489 MB."

    /** The app: what it keeps about each model, the sentence the open screen heard, and the presses it got. */
    private val kept = mutableMapOf<String, String>()
    private var heard: String? = null
    private val presses = mutableListOf<String>()

    /** A first-run page built anew. It knows nothing of an earlier one; the app hands it its reader, as it does for every view. */
    private fun newFirstRun(ready: Boolean = false): FirstRunController {
        heard = null
        return FirstRunController(
            handler = SetupIntentHandler(
                FakeSetupPlatform(PlatformStatus(overlay = false, microphone = false, notifications = false, accessibility = false, sdkInt = 36)),
                FakeBreakerSwitch(false), { false }, { null }, { 0 }, { }, SetupScreen(),
            ),
            modelReady = { false },
            downloadLine = { heard },
            onDownloadModel = { },
            onFinished = { },
            onDownloadModelId = { id -> presses.add(id); kept.clear() },
            models = { listOf("small", "parakeet").map { FirstRunModel(it, "Better", 2, 489, ready) } },
        ).also { page -> page.takeRefusal { id -> kept[id] } }
    }

    /** The app asks for the model [id]: it keeps the ask, and the open page hears it. */
    private fun asks(page: FirstRunController, id: String) {
        kept[id] = ask
        heard = ask
        page.downloadStopped()
    }

    /** The sentence above the model buttons: the page draws it there only for a try that ended. */
    private fun seenOn(page: FirstRunController): String? = page.shown().download.let { if (it.phase == DownloadPhase.FAILED) it.line else null }

    private fun row(id: String, installed: Boolean): ModelRowItem = ModelRowItem(
        id = id, label = "Better", rating = 2, sizeMb = 489, installed = installed, inUse = false, line = null,
        refusal = modelRefusalLine(id, installed) { kept[it] },
    )

    /** The sentences of a Settings screen built anew, by model. */
    private fun seenInSettings(installed: Boolean = false): Map<String, String> =
        modelRowsBlock(listOf("small", "parakeet").map { row(it, installed) }).flatten().filterIsInstance<Label>()
            .filter { it.id.endsWith(".refusal") }.associate { it.id.split(".")[2] to it.text }

    @Test
    fun `a first-run page that is built anew shows the ask, and the press on it reaches the app`() {
        val first = newFirstRun()
        first.tapModel("parakeet")
        asks(first, "parakeet")
        assertEquals("the page that heard it", ask, seenOn(first))
        val second = newFirstRun()
        assertEquals("the new page", ask, seenOn(second))
        second.refresh()
        assertEquals("the new page, read again when the app is back in front", ask, seenOn(second))
        second.tapModel("parakeet")
        assertEquals("the buttons work", listOf("parakeet", "parakeet"), presses)
        second.downloadProgress(0, 0)
        assertEquals("under the bar of the download", null, second.shown().download.line)
    }

    @Test
    fun `an ask that comes after the page was built anew is shown there too`() {
        newFirstRun().tapModel("parakeet")
        val open = newFirstRun()
        assertEquals("while the source is asked", null, seenOn(open))
        asks(open, "parakeet")
        assertEquals("the open page heard it", ask, seenOn(open))
        val nobody = newFirstRun().also { kept.clear() }
        kept["small"] = ask
        nobody.refresh()
        assertEquals("a page that was not in front reads it when it is back", ask, seenOn(nobody))
    }

    @Test
    fun `a new first-run page shows nothing when nothing stands, or when the models are on the phone`() {
        assertEquals("nothing kept", DownloadPhase.IDLE to null, newFirstRun().shown().download.let { it.phase to it.line })
        kept["parakeet"] = ask
        assertEquals("a model that is on the phone has no button", null, seenOn(newFirstRun(ready = true)))
        assertEquals("a sentence about a model that is not offered", null, seenOn(newFirstRun().also { kept.clear(); kept["other"] = ask; it.refresh() }))
    }

    @Test
    fun `a new first-run page during a download keeps the bar`() {
        val page = newFirstRun()
        page.downloadProgress(12, 489)
        kept["parakeet"] = ask
        page.refresh()
        assertEquals("the bar", DownloadPhase.RUNNING to 12, page.shown().download.let { it.phase to it.doneMb })
    }

    @Test
    fun `a Settings screen that is built anew shows the ask in the row of its model`() {
        kept["parakeet"] = ask
        repeat(2) { assertEquals("opening ${it + 1}", mapOf("parakeet" to ask), seenInSettings()) }
        assertEquals("a model on the phone has no Download to tap", emptyMap<String, String>(), seenInSettings(installed = true))
    }

    /** The first-run view and its page as text: the view takes the reader and draws, and the sentence stands above the buttons. */
    private fun problemsOf(view: String, page: String): List<String> {
        val host = shaped(withoutCommentsAndStrings(view))
        val ended = shaped(withoutCommentsAndStrings(page)).substringAfter("DownloadPhase.IDLE, DownloadPhase.FAILED -> {", "").substringBefore("DownloadPhase.RUNNING ->")
        val sentence = ended.indexOf("if (download.phase == DownloadPhase.FAILED) download.line?.let { page.addView(dangerText(it)) }".let(::shaped))
        return listOfNotNull(
            "the view does not take the reader and draw".takeUnless { "override fun showModelRefusal(sentence: (id: String) -> String?) {controller.takeRefusal(sentence) draw()}" in host },
            "the sentence is not above the buttons".takeUnless { sentence in 0 until ended.indexOf("fullButton(") },
        )
    }

    @Test
    fun `the first-run view takes the reader, and its page draws the sentence above the buttons`() {
        val view = mainSourceOf("render/FirstRunHostView.kt")
        val page = mainSourceOf("render/FirstRunDownloadPage.kt")
        assertEquals("the real files", emptyList<String>(), problemsOf(view, page))
        val taken = "controller.takeRefusal(sentence)\n        draw()"
        assertTrue("the text to change is there", taken in view)
        assertEquals(listOf("the view does not take the reader and draw"), problemsOf(view.replace(taken, "controller.takeRefusal(sentence)"), page))
        val drawn = "if (download.phase == DownloadPhase.FAILED) download.line?.let { page.addView(dangerText(it)) }\n"
        assertTrue("the text to change is there", drawn in page)
        assertEquals(listOf("the sentence is not above the buttons"), problemsOf(view, page.replace(drawn, "\n")))
    }
}
