package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-text rules for the voice phrases in the settings host, which needs a device to run: the host hands the app's
 * reading to the handler and draws, and the press on the row's button is answered with the app's callback before the
 * catch-all branch, which would refuse it. Each rule holds on the real file and is reported on an edited copy of it.
 * Comments are removed and white space is made into one space.
 */
class SettingsPhraseHostRulesTest {
    private val code = withoutComments(mainSourceOf("render/SettingsHostView.kt")).replace(Regex("""\s+"""), " ")

    private val giveLine =
        "override fun showPhrases(state: () -> Int, sizeMb: Int, onDownload: () -> Unit) { " +
            "handler.showingPhrases { phraseRowOf(state(), sizeMb) } onPhrasesPress = onDownload refresh() }"

    private val pressLine = "intent is ScreenIntent.Setup && intent.action == PhraseActions.DOWNLOAD -> onPhrasesPress()"

    private fun countOf(text: String, part: String): Int = text.split(part).size - 1

    private fun problems(text: String): List<String> = listOfNotNull(
        "the host does not hand the reading and the press on and draw".takeIf { countOf(text, giveLine) != 1 },
        "the press on the phrases' button is not answered with the callback".takeIf { countOf(text, pressLine) != 1 },
        "the press on the phrases' button is answered after the catch-all branch".takeIf {
            text.indexOf(pressLine) > text.indexOf("else -> { handler.showing(rowNow())")
        },
    )

    @Test
    fun `the host hands the reading to the handler, keeps the press and draws`() {
        assertTrue("settings host: phrases: a reading taken once must be reported",
            problems(code.replace("handler.showingPhrases { phraseRowOf(state(), sizeMb) }", "val row = phraseRowOf(state(), sizeMb) handler.showingPhrases { row }")).isNotEmpty())
        assertTrue("settings host: phrases: a missing drawing must be reported",
            problems(code.replace("onPhrasesPress = onDownload refresh()", "onPhrasesPress = onDownload")).isNotEmpty())
        assertTrue("settings host: phrases: the rules on the real file: ${problems(code)}", problems(code).isEmpty())
    }

    @Test
    fun `a press on the phrases' button reaches the app`() {
        assertTrue("settings host: phrases: a deleted press must be reported", problems(code.replace("$pressLine ", "")).isNotEmpty())
        assertTrue("settings host: phrases: a press answered by the speech model must be reported",
            problems(code.replace("-> onPhrasesPress()", "-> onDownloadModel()")).isNotEmpty())
        assertTrue("settings host: phrases: the rules on the real file: ${problems(code)}", problems(code).isEmpty())
    }
}
