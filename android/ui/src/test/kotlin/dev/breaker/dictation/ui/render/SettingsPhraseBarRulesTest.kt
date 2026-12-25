package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-text rules for the voice phrases' download bar, because no JVM test can build the settings view: the host
 * answers the three calls with that bar and draws, and places it at every drawing by the answer the row is drawn from;
 * the bar's own file keeps one bar and puts it right under the row's line. Each rule holds on the real files, and each
 * edited copy is reported by the rule it breaks. Comments are removed and white space is made into one space.
 */
class SettingsPhraseBarRulesTest {

    private fun host(): String = flat("render/SettingsHostView.kt")

    private fun bar(): String = flat("render/PhraseBar.kt")

    private fun flat(path: String): String = pinFlat(withoutComments(mainSourceOf(path)))

    private fun countOf(text: String, part: String): Int = text.split(part).size - 1

    private val field = "private val phraseBar = PhraseBar(context, themes)"
    private val placement = "phraseBar.place(column, handler.phrasesDownloading, rendered.theme)"

    /** The whole step list of the placement, so that a further condition or an early return cannot hide between two steps. */
    private val placeBody = "{ (bar.parent as? ViewGroup)?.removeView(bar) bar.setTheme(theme) if (!downloading) return " +
        "val line = findTagged(column, SettingsPhraseIds.LINE) ?: return val row = line.parent as? LinearLayout ?: return " +
        "val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) " +
        "params.topMargin = (spaceDp(theme.metrics, Space.S) * column.resources.displayMetrics.density).toInt() " +
        "row.addView(bar, row.indexOfChild(line) + 1, params) }"

    private val progress =
        "override fun phrasesProgress(doneMb: Int, totalMb: Int) { phraseBar.progress(doneMb, totalMb) show(refreshed()) }"
    private val checking = "override fun phrasesChecking() { phraseBar.checking() show(refreshed()) }"
    private val stopped = "override fun phrasesStopped() { phraseBar.stopped() show(refreshed()) }"

    private fun callProblems(text: String): List<String> = listOfNotNull(
        "a progress report does not move the phrases' bar and draw".takeIf { countOf(text, progress) != 1 },
        "the checking report does not reach the phrases' bar and draw".takeIf { countOf(text, checking) != 1 },
        "the end does not clear the phrases' bar and draw".takeIf { countOf(text, stopped) != 1 },
        "a speech model report moves the phrases' bar".takeIf {
            listOf("downloadProgress", "downloadChecking", "downloadStopped")
                .any { pinBodyOf(text, "override fun $it(").contains("phraseBar") }
        },
    )

    private fun placementProblems(text: String): List<String> {
        val show = pinBodyOf(text, "internal fun show(")
        return listOfNotNull(
            "the bar is not placed once at every drawing by the row's own answer and theme".takeIf {
                countOf(text, "phraseBar.place(") != 1 || countOf(show, placement) != 1
            },
            "a condition stands before the placement".takeIf { countOf(show, "if (running) placeBar(column) $placement ") != 1 },
            "the bar is placed before the new rows are drawn".takeIf { show.indexOf(placement) < show.indexOf("addView(column)") },
            "the bar is not built once, before the first drawing".takeIf {
                countOf(text, field) != 1 || text.indexOf(field) > text.indexOf(" init { ")
            },
        )
    }

    private fun barProblems(text: String): List<String> {
        val place = pinBodyOf(text, "fun place(")
        return listOfNotNull(
            "the file does not keep one bar, in the theme the screen begins with".takeIf {
                countOf(text, "DownloadBarView(") != 1 ||
                    countOf(text, "private val bar = DownloadBarView(context, Themes.of(themes.state.shown))") != 1
            },
            "the amounts do not reach the bar unchanged".takeIf {
                countOf(text, "fun progress(doneMb: Int, totalMb: Int) = bar.setProgress(doneMb, totalMb)") != 1
            },
            "the checking state does not reach the bar".takeIf { countOf(text, "fun checking() = bar.setChecking()") != 1 },
            "the end does not forget the amount".takeIf { countOf(text, "fun stopped() = bar.setProgress(0, 0)") != 1 },
            "the bar does not leave its old page first".takeUnless {
                place.startsWith("{ (bar.parent as? ViewGroup)?.removeView(bar) ")
            },
            "the bar does not take the drawn theme".takeIf { countOf(place, "bar.setTheme(theme)") != 1 },
            "the bar is placed while nothing downloads".takeUnless {
                place.indexOf("if (!downloading) return ") in 0 until place.indexOf("addView(")
            },
            "the bar does not look for the line of the phrases' row".takeIf {
                countOf(place, "val line = findTagged(column, SettingsPhraseIds.LINE) ?: return val row = line.parent as? LinearLayout ?: return") != 1
            },
            "the bar is not as wide as the row".takeIf {
                countOf(place, "LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)") != 1
            },
            "the bar does not keep the row's gap to the line".takeIf {
                countOf(place, "params.topMargin = (spaceDp(theme.metrics, Space.S) * column.resources.displayMetrics.density).toInt()") != 1
            },
            "the bar does not stand right under the line".takeIf { countOf(place, "row.addView(bar, row.indexOfChild(line) + 1, params)") != 1 },
            "the placement has a step or a condition of another kind".takeIf { place != placeBody },
        )
    }

    /** [text] with [old] made into [new], and only when [old] stands in it exactly once. */
    private fun edited(text: String, old: String, new: String): String {
        assertEquals("the text to change is not in the source exactly once: $old", 1, countOf(text, old))
        return text.replace(old, new)
    }

    private fun assertFires(problems: List<String>, part: String) =
        assertTrue("settings: phrase bar: the edit must be reported with '$part', got $problems", problems.any { it.contains(part) })

    @Test
    fun `the host answers the three phrase calls with the phrases' own bar`() {
        val real = host()
        assertEquals("settings: phrase bar: the calls", emptyList<String>(), callProblems(real))
        assertFires(callProblems(edited(real, "phraseBar.progress(doneMb, totalMb)", "downloadBar.progress(doneMb, totalMb)")), "progress report")
        assertFires(callProblems(edited(real, "phraseBar.checking() show(refreshed())", "phraseBar.checking()")), "checking report")
        assertFires(callProblems(edited(real, "phraseBar.stopped() ", "")), "the end")
        assertFires(callProblems(edited(real, "downloadBar.setChecking()", "downloadBar.setChecking() phraseBar.checking()")), "speech model report")
    }

    @Test
    fun `the host places the bar at every drawing by the answer the row is drawn from`() {
        val real = host()
        assertEquals("settings: phrase bar: the placement", emptyList<String>(), placementProblems(real))
        assertFires(placementProblems(edited(real, "$placement ", "")), "not placed once")
        assertFires(placementProblems(edited(real, placement, "phraseBar.place(column, true, rendered.theme)")), "not placed once")
        assertFires(placementProblems(edited(real, placement, "if (!running) $placement")), "a condition stands before")
        assertFires(placementProblems(edited(edited(real, "$placement ", ""), "addView(column)", "$placement addView(column)")), "before the new rows")
        assertFires(placementProblems(edited(edited(real, "$field ", ""), " init { ", " init { } $field init { ")), "before the first drawing")
    }

    @Test
    fun `the phrases keep one bar of their own and forget the amount at the end`() {
        val real = bar()
        assertEquals("settings: phrase bar: the bar", emptyList<String>(), barProblems(real))
        assertFires(barProblems(edited(real, "DownloadBarView(context, Themes.of(themes.state.shown))", "DownloadBarView(context, theme)")), "one bar")
        assertFires(barProblems(edited(real, "bar.setProgress(doneMb, totalMb)", "bar.setProgress(doneMb, 0)")), "unchanged")
        assertFires(barProblems(edited(real, "= bar.setChecking()", "= Unit")), "checking state")
        assertFires(barProblems(edited(real, "fun stopped() = bar.setProgress(0, 0)", "fun stopped() = Unit")), "forget the amount")
    }

    @Test
    fun `the bar stands right under the row's line and only while the phrases download`() {
        val real = bar()
        assertEquals("settings: phrase bar: the place", emptyList<String>(), barProblems(real))
        assertFires(barProblems(edited(real, "(bar.parent as? ViewGroup)?.removeView(bar) ", "")), "old page")
        assertFires(barProblems(edited(real, "bar.setTheme(theme) ", "")), "drawn theme")
        assertFires(barProblems(edited(real, "if (!downloading) return ", "")), "nothing downloads")
        assertFires(barProblems(edited(real, "SettingsPhraseIds.LINE", "SettingsPhraseIds.ROW")), "line of the phrases' row")
        assertFires(barProblems(edited(real, "LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT", "LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT")), "as wide as the row")
        assertFires(barProblems(edited(real, "Space.S)", "Space.NONE)")), "gap to the line")
        assertFires(barProblems(edited(real, "* column.resources.displayMetrics.density", "* 0f")), "gap to the line")
        assertFires(barProblems(edited(real, "row.indexOfChild(line) + 1", "0")), "right under the line")
        assertFires(barProblems(edited(real, "row.addView(bar,", "if (row.childCount > 1) row.addView(bar,")), "a condition of another kind")
    }
}
