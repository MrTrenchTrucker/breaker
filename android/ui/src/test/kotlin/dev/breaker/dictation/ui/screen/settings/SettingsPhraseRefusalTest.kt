package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.ThemeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentence of a refused download in the voice phrases' row. It stands under the row's line and over the button
 * while the phrases are missing, in the app's own words, until the app takes it away. In every other state, and
 * without a sentence, the row is drawn as if there were none.
 */
class SettingsPhraseRefusalTest {

    private val sentence = "Your server is still getting this model. Try again in a few minutes."
    private val other = "GitHub is busy. Try again in 12 minutes."

    private val missingRows = listOf(PhraseRow.Missing, PhraseRow.Ask(18))

    private val store = FakeSettingsStore(NONDEFAULT.copy(wakeListening = true))
    private val handler = SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())

    private fun childrenOf(row: PhraseRow?): List<Node> = (phraseRow(row, voiceOn = true)[1] as Box).children

    private fun nodesOf(result: Rendered): List<Node> = result.screen.nodes.flatMap { it.flatten() }

    /** The refusal that [result] draws, or null when it draws none. */
    private fun refusalIn(result: Rendered): String? =
        nodesOf(result).filterIsInstance<Label>().singleOrNull { it.id == "settings.phrases.refused" }?.text

    @Test
    fun `the sentence stands between the line and the button of missing phrases`() {
        for (row in missingRows) {
            val without = childrenOf(row)
            val children = childrenOf(refusedPhraseRow(row, sentence))
            assertEquals("$row", listOf("settings.phrases.line", "settings.phrases.refused", "settings.phrases.download"), children.map { it.id })
            assertEquals("the line and the button of $row", without, listOf(children.first(), children.last()))
            val drawn = children[1] as Label
            assertEquals("the words with $row", sentence, drawn.text)
            assertEquals("the colour with $row", PaletteSlot.DANGER, drawn.color)
            assertTrue("the button must take a press with $row", (children.last() as Action).enabled)
        }
    }

    @Test
    fun `a row that is not missing never carries the sentence`() {
        for (row in listOf(PhraseRow.Ready, PhraseRow.Downloading(18))) assertSame("$row", row, refusedPhraseRow(row, sentence))
        assertNull("no row", refusedPhraseRow(null, sentence))
    }

    @Test
    fun `no sentence or a blank one leaves the row as it is`() {
        for (row in missingRows) {
            for (none in listOf(null, "", "   ")) assertSame("$row with '$none'", row, refusedPhraseRow(row, none))
        }
    }

    @Test
    fun `the handler draws the sentence until the app takes it away`() {
        handler.showingPhrases { PhraseRow.Missing }
        val before = handler.current()
        assertNull("before a refusal", refusalIn(before))
        handler.showingPhraseRefusal(sentence)
        assertEquals("after the refusal", sentence, refusalIn(handler.current()))
        assertEquals("a drawing for another change", sentence, refusalIn(handler.handle(ScreenIntent.ToggleTheme)))
        handler.showingPhraseRefusal(other)
        assertEquals("after the next refusal", other, refusalIn(handler.current()))
        handler.showingPhraseRefusal(null)
        assertNull("after the app took it away", refusalIn(handler.current()))
        assertEquals("the rows of a screen without a sentence", nodesOf(before).map { it.id }, nodesOf(handler.current()).map { it.id })
    }

    @Test
    fun `a sentence that comes before the row is drawn with the row`() {
        handler.showingPhraseRefusal(sentence)
        assertNull("no row yet", refusalIn(handler.current()))
        handler.showingPhrases { PhraseRow.Ask(18) }
        assertEquals(sentence, refusalIn(handler.current()))
    }

    @Test
    fun `the sentence is not drawn while the phrases download, are ready or Voice control is off`() {
        var now: PhraseRow = PhraseRow.Downloading(18)
        handler.showingPhrases { now }
        handler.showingPhraseRefusal(sentence)
        assertNull("while they download", refusalIn(handler.current()))
        assertTrue("the bar still has its place", handler.phrasesDownloading)
        now = PhraseRow.Ready
        assertNull("once they are ready", refusalIn(handler.current()))
        now = PhraseRow.Missing
        assertNull("with Voice control off", refusalIn(handler.handle(ScreenIntent.SetSetting(SettingsIds.KEY_VOICE_CONTROL, "false"))))
        assertFalse("a refused row has no bar", handler.phrasesDownloading)
    }

    /** Source text, because no JVM test can build the settings view: the host hands the sentence on, then draws. */
    @Test
    fun `the host gives the sentence to the handler and draws`() {
        val rule = "override fun phrasesRefused(sentence: String?) { handler.showingPhraseRefusal(sentence) show(refreshed()) }"
        val code = withoutComments(mainSourceOf("render/SettingsHostView.kt")).replace(Regex("""\s+"""), " ")
        fun holds(text: String): Boolean = text.split(rule).size == 2
        assertTrue("settings host: a refusal of the voice phrases is not handed on and drawn", holds(code))
        for ((old, new) in listOf(
            "handler.showingPhraseRefusal(sentence) show(refreshed())" to "handler.showingPhraseRefusal(sentence)",
            "handler.showingPhraseRefusal(sentence)" to "handler.showingPhraseRefusal(null)",
        )) {
            assertTrue("settings host: the text to change is not in the source: $old", code.contains(old))
            assertFalse("settings host: the edit must be reported: $new", holds(code.replace(old, new)))
        }
    }

    @Test
    fun `a view with no row for the phrases takes the sentence and does nothing`() {
        var redraws = 0
        val bare = object : DownloadControl {
            override fun refresh() {
                redraws++
            }

            override fun focusDownload(): Boolean = false
        }
        bare.phrasesRefused(sentence)
        bare.phrasesRefused(null)
        assertEquals("the redraws the refusal caused", 0, redraws)
    }
}
