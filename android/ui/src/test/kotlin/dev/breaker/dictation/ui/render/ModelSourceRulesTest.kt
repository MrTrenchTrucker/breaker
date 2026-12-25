package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.shaped
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * How the line about a model's source gets from the app onto the two screens, pinned as text, because no JVM test can
 * build a view. The first run draws it as the last line under the bar while the model downloads or is checked, below
 * the app's sentence, and changes both in place at each report. Settings asks for it at every drawing. Each rule holds on the real files and is
 * shown to fire on edited copies, and each edit first proves that the text it changes is there exactly once.
 */

private const val HOST = "render/FirstRunHostView.kt"
private const val PAGE = "render/FirstRunDownloadPage.kt"
private const val SETTINGS = "render/SettingsHostView.kt"

private fun codeOf(text: String): String = shaped(withoutCommentsAndStrings(text))

/** What is wrong: the reason of each rule whose text does not stand in its part of the code. */
private fun missing(rules: List<Triple<String, String, String>>): List<String> =
    rules.filterNot { (part, needed, _) -> part.contains(shaped(needed)) }.map { it.third }

private fun hostProblems(text: String): List<String> {
    val code = codeOf(text)
    val draw = pinBodyOf(code, "private fun draw()")
    val tap = pinBodyOf(code, "private fun downloadModelTap(")
    return missing(
        listOf(
            Triple(draw, "showLines(page) if (page.hasBar)", "a drawing does not show the two lines"),
            Triple(
                pinBodyOf(code, "private fun showLines("),
                "val shown = controller.shown() page.showLines(shown.download.line, source.lineFor(shown.models))",
                "the two lines are not those of now",
            ),
            Triple(tap, "source.pressed(id) controller.tapModel(id)", "the pressed model is not kept before its download starts"),
            Triple(
                pinBodyOf(code, "override fun downloadProgress("),
                "live.showProgress(doneMb, totalMb) showLines(live)",
                "a report does not change the two lines in place",
            ),
            Triple(pinBodyOf(code, "override fun showModelSource("), "source.reader = line draw()", "the app's answer is not taken and drawn"),
        ),
    ) + listOfNotNull(
        "the source is not there at the first drawing".takeUnless {
            code.indexOf("private val source = FirstRunSource()") in 0 until code.indexOf(" init {")
        },
    )
}

private fun pageProblems(text: String): List<String> {
    val code = codeOf(text)
    val running = pinBodyOf(code, "DownloadPhase.RUNNING ->")
    val checking = pinBodyOf(code, "DownloadPhase.CHECKING, DownloadPhase.READY ->")
    val last = "sentence = lineUnder(page), source = lineUnder(page))"
    return missing(
        listOf(
            Triple(running, "DownloadPage(page, bar, percent, mb, $last", "no sentence and source last while the model downloads"),
            Triple(checking, "DownloadPage(page, bar, null, null, $last", "no sentence and source last while the model is checked"),
            Triple(pinBodyOf(code, "fun showLines("), "put(sentence, line) put(source, from)", "a line stands in the other one's place"),
            Triple(pinBodyOf(code, "private fun put("), "text = line.orEmpty() view?.visibility = ", "the line is not shown as given"),
            Triple(pinBodyOf(code, "private fun put("), "visibility = if (line == null) View.GONE else View.VISIBLE", "no line still takes room"),
            Triple(code, "mutedText().apply { visibility = View.GONE }.also { page.addView(it) }", "the line is not muted and out of the way at first"),
        ),
    ) + listOfNotNull("a page with no download has a line".takeIf { code.split("lineUnder(page)").size != 5 })
}

private fun settingsProblems(text: String): List<String> {
    val code = codeOf(text)
    return missing(
        listOf(
            Triple(
                pinBodyOf(code, "private fun modelRowsNow()"),
                "source = modelSourceLine(offered.id, installed, offered.id == downloading, modelSource)",
                "a row does not get its model's source",
            ),
            Triple(pinBodyOf(code, "override fun showModelSource("), "modelSource = line show(refreshed())", "the app's answer is not taken and drawn"),
        ),
    ) + listOfNotNull(
        "the reader is not there at the first drawing".takeUnless {
            code.indexOf(shaped("private var modelSource: (String) -> String? = { null }")) in 0 until code.indexOf(" init {")
        },
    )
}

private fun editOnce(text: String, old: String, new: String): String {
    assertEquals("the text to change is not present exactly once: $old", 1, text.split(old).size - 1)
    return text.replace(old, new)
}

private fun assertFires(problems: List<String>, reason: String) =
    assertTrue("nothing fired, expected '$reason' in $problems", problems.any { it.contains(reason) })

/** The source line on its way to the first run and to Settings: the rules on the real files, and edited copies that must fail. */
class ModelSourceRulesTest {
    @Test
    fun `the first-run host shows the sentence and the source of now at a drawing and at a report`() {
        val real = mainSourceOf(HOST)
        assertEquals("the real host", emptyList<String>(), hostProblems(real))
        assertFires(hostProblems(editOnce(real, "                showLines(page)\n", "")), "a drawing does not")
        assertFires(hostProblems(editOnce(real, "page.showLines(shown.download.line, ", "page.showLines(null, ")), "not those of now")
        assertFires(hostProblems(editOnce(real, "source.lineFor(shown.models))", "null)")), "not those of now")
        assertFires(hostProblems(editOnce(real, "source.pressed(id)", "")), "not kept before")
        assertFires(hostProblems(editOnce(real, "            showLines(live)\n", "")), "a report does not")
        assertFires(hostProblems(editOnce(real, "source.reader = line\n        draw()", "source.reader = line")), "not taken and drawn")
        assertFires(hostProblems(editOnce(real, "    private val source = FirstRunSource()\n", "")), "first drawing")
    }

    @Test
    fun `the page keeps two muted lines last, the sentence and the source, while the model downloads and while it is checked`() {
        val real = mainSourceOf(PAGE)
        assertEquals("the real page", emptyList<String>(), pageProblems(real))
        assertFires(pageProblems(editOnce(real, "percent, mb, sentence = lineUnder(page), source = lineUnder(page))", "percent, mb, sentence = lineUnder(page))")), "while the model downloads")
        assertFires(pageProblems(editOnce(real, "null, null, sentence = lineUnder(page), source = lineUnder(page))", "null, null, source = lineUnder(page))")), "while the model is checked")
        assertFires(pageProblems(editOnce(real, "DownloadPage(page, null, null, null)", "DownloadPage(page, null, null, null, lineUnder(page))")), "no download")
        assertFires(pageProblems(editOnce(real, "put(sentence, line)\n        put(source, from)", "put(sentence, from)\n        put(source, line)")), "other one's place")
        assertFires(pageProblems(editOnce(real, "text = line.orEmpty()", "text = line.orEmpty().trim()")), "not shown as given")
        assertFires(pageProblems(editOnce(real, "if (line == null) View.GONE", "if (line == null) View.INVISIBLE")), "takes room")
        assertFires(pageProblems(editOnce(real, "mutedText(\"\").apply { visibility = View.GONE }", "mutedText(\"\")")), "out of the way")
    }

    @Test
    fun `the settings host asks for the source at every drawing`() {
        val real = mainSourceOf(SETTINGS)
        assertEquals("the real settings host", emptyList<String>(), settingsProblems(real))
        assertFires(settingsProblems(editOnce(real, "modelSourceLine(offered.id, installed, offered.id == downloading, modelSource)", "null")), "does not get")
        assertFires(settingsProblems(editOnce(real, "modelSource = line\n        show(refreshed())", "modelSource = line")), "not taken and drawn")
        assertFires(settingsProblems(editOnce(real, "    private var modelSource: (String) -> String? = { null }\n", "")), "first drawing")
    }
}
