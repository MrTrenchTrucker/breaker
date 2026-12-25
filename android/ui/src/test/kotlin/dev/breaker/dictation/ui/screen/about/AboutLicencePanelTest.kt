package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.render.displayText
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The license panel as it is drawn: one row for each license of the shared layout, with its readable title, and the
 * text of one file under its row. Every step is a tap, as the host hands it on. That a long title goes on over more
 * lines, and that a row reports its tap, needs the platform, so both are read as text, and each rule is shown to fire.
 */
class AboutLicencePanelTest {

    private val licenses = "LICENCES"
    private val second = "LICENCE:licenses/parakeet-tdt-0.6b-v3.NOTICE.txt"
    private val fourth = "LICENCE:licenses/commons-codec.NOTICE.txt"
    private val last = "LICENCE:${AboutLayout.LICENSES.last().file}"

    private fun after(vararg taps: String, read: (String) -> String? = { "The text of $it." }): Screen {
        val screen = AboutScreen()
        screen.licences = taps.fold(AboutLicences()) { held, tap -> checkNotNull(toggled(held, tap, read)) { "refused: $tap" } }
        return screen.render()
    }

    private fun rowsOf(screen: Screen): List<Box> =
        screen.nodes.filterIsInstance<Box>().filter { it.id.startsWith("about.licence.") }

    private fun idsBelow(screen: Screen, id: String): List<String> = screen.nodes.map { it.id }.dropWhile { it != id }.drop(1)

    @Test
    fun `the panel is closed when the screen opens`() {
        assertEquals(PAGE_WITHOUT_FACTS, AboutScreen().render().nodes.map { it.id })
        assertEquals(emptyList<String>(), everyNode(after()).map { it.id }.filter { it.startsWith("about.licence.") })
    }

    @Test
    fun `the open panel has one row for each license of the layout, in its order`() {
        val rows = rowsOf(after(licenses))
        assertEquals("rows of the panel", 21, rows.size)
        assertEquals(
            AboutLayout.LICENSES.mapIndexed { index, license ->
                Box(
                    id = "about.licence.$index",
                    onClick = ScreenIntent.About("LICENCE:${license.file}"),
                    pad = Space.L,
                    children = listOf(Label("about.licence.$index.title", license.title, TypeRole.BODY, PaletteSlot.TEXT)),
                )
            },
            rows,
        )
        assertEquals("Breaker: Apache License 2.0", (rows[0].children.single() as Label).text)
        assertEquals("Parakeet TDT 0.6B v3 by NVIDIA: CC BY 4.0", (rows[1].children.single() as Label).text)
    }

    @Test
    fun `no title is a file name and none is drawn in capitals`() {
        for (row in rowsOf(after(licenses))) {
            val title = row.children.single() as Label
            assertFalse("${row.id} must be drawn as it is written", title.caps)
            assertFalse("${row.id} shows a file name: ${title.text}", Regex("""\.(txt|md)\b|/|_""").containsMatchIn(title.text))
        }
    }

    @Test
    fun `the longest title is drawn whole`() {
        val longest = AboutLayout.LICENSES.maxByOrNull { it.title.length }!!
        assertEquals("Parakeet TDT 0.6B v3 by NVIDIA: CC BY 4.0", longest.title)
        val label = rowsOf(after(licenses))[AboutLayout.LICENSES.indexOf(longest)].children.single() as Label
        assertEquals(longest.title, displayText(label.text, label.caps))
    }

    private val renderer: String by lazy {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/render/ScreenRenderer.kt")
        assertTrue("about licence panel: no source at ${file.absolutePath}", file.isFile)
        file.readText()
    }

    /** What keeps a label from showing all its words over as many lines as they need. */
    private fun cutsIn(text: String): List<String> {
        val label = COMMENT.replace(text.substringAfter("private fun labelOf(", "").substringBefore("\n\n"), "")
        val row = text.substringAfter("private fun rowParams()", "").substringBefore("\n\n")
        return listOfNotNull(
            "a label does not draw its own words".takeUnless { label.contains("text = displayText(node.text, node.caps)") },
            "a label has a limit of lines or of height".takeIf { LIMIT.containsMatchIn(label) },
            "a label does not take the height of its text"
                .takeUnless { label.contains("layoutParams = rowParams()") && row.contains("MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)") },
        )
    }

    @Test
    fun `a label goes on over as many lines as it needs`() {
        assertEquals(emptyList<String>(), cutsIn(renderer))
        val draws = "            text = displayText(node.text, node.caps)\n"
        assertEquals("the line that draws the words of a label", 1, renderer.split(draws).size - 1)
        for (limit in listOf("maxLines = 1", "setMaxLines(2)", "setLines(1)", "isSingleLine = true", "setSingleLine()", "ellipsize = TextUtils.TruncateAt.END", "maxHeight = 48", "setHorizontallyScrolling(true)")) {
            assertEquals(limit, listOf("a label has a limit of lines or of height"), cutsIn(renderer.replace(draws, "$draws            $limit\n")))
        }
        assertEquals(listOf("a label does not draw its own words"), cutsIn(renderer.replace(draws, "            text = node.id\n")))
        val rowParams = renderer.substringAfter("private fun rowParams()").substringBefore("\n\n")
        val flat = renderer.replace(rowParams, rowParams.replace("WRAP_CONTENT", "MATCH_PARENT"))
        assertEquals(listOf("a label does not take the height of its text"), cutsIn(flat))
    }

    /** What keeps a box from reporting its own intent, once for each tap, whatever the box looks like. */
    private fun tapProblemsIn(text: String): List<String> {
        val box = COMMENT.replace(text.substringAfter("private fun boxOf(", "").substringBefore("\n\n"), "")
        return listOfNotNull(
            "a tap on a box does not report its own intent".takeUnless { box.contains("\n$REPORTS_TAP\n") },
            "a box does not report a tap once".takeUnless { box.split("setOnClickListener").size == 2 && box.split("onIntent(").size == 2 },
        )
    }

    @Test
    fun `a tap on a box reports the intent of that box, once`() {
        assertEquals(emptyList<String>(), tapProblemsIn(renderer))
        assertEquals("the line that reports the tap", 1, renderer.split(REPORTS_TAP).size - 1)
        val notItsOwn = "a tap on a box does not report its own intent"
        val notOnce = "a box does not report a tap once"
        val line = REPORTS_TAP.trim()
        for ((other, problems) in listOf(
            "" to listOf(notItsOwn, notOnce),
            "// $line" to listOf(notItsOwn, notOnce),
            "node.onClick?.let { setOnClickListener { onIntent(ScreenIntent.Back) } }" to listOf(notItsOwn),
            "if (node.horizontal) $line" to listOf(notItsOwn),
            "$line\n$REPORTS_TAP" to listOf(notOnce),
        )) {
            assertEquals("instead of the line: '$other'", problems, tapProblemsIn(renderer.replace(line, other)))
        }
    }

    @Test
    fun `the panel stands directly under its button and above the convoy line`() {
        assertEquals(
            (0..20).flatMap { listOf("about.licence.$it", "about.licence.$it.line") } + listOf("about.gap.convoy", "about.part.convoy"),
            idsBelow(after(licenses), "about.button.licenses"),
        )
    }

    @Test
    fun `a tap on the second row shows its text under it, and a second tap hides it`() {
        val shown = after(licenses, second)
        assertEquals("about.licence.text", idsBelow(shown, "about.licence.1").first())
        assertEquals(
            Label("about.licence.text", "The text of licenses/parakeet-tdt-0.6b-v3.NOTICE.txt.", TypeRole.BODY, PaletteSlot.TEXT_MUTED),
            nodeOf<Label>(shown, "about.licence.text"),
        )
        assertEquals("the page after the second tap", after(licenses), after(licenses, second, second))
    }

    @Test
    fun `a line stands under every row, the last one too, and under an open text`() {
        val lines = (0..20).map { TrimStripe("about.licence.$it.line") }
        assertEquals("the lines of the list", lines, after(licenses).nodes.filter { it.id.endsWith(".line") })
        assertEquals(
            "under the second row, with its text open",
            listOf("about.licence.text", "about.licence.1.line", "about.licence.2"),
            idsBelow(after(licenses, second), "about.licence.1").take(3),
        )
        assertEquals(
            "under the last row, with its text open",
            listOf("about.licence.text", "about.licence.20.line", "about.gap.convoy"),
            idsBelow(after(licenses, last), "about.licence.20").take(3),
        )
        assertEquals("the closed list", emptyList<String>(), after().nodes.map { it.id }.filter { it.startsWith("about.licence.") })
    }

    @Test
    fun `a tap on another row moves the text`() {
        val moved = after(licenses, second, fourth)
        assertEquals("about.licence.text", idsBelow(moved, "about.licence.3").first())
        assertEquals("The text of licenses/commons-codec.NOTICE.txt.", nodeOf<Label>(moved, "about.licence.text").text)
    }

    @Test
    fun `a file that cannot be read says so under its row`() {
        val unread = after(licenses, second) { null }
        assertEquals("about.licence.text", idsBelow(unread, "about.licence.1").first())
        assertEquals("This license could not be read.", nodeOf<Label>(unread, "about.licence.text").text)
    }

    @Test
    fun `the button closes the panel and forgets the open text`() {
        assertEquals("the page after closing", after(), after(licenses, second, licenses))
        assertEquals("the page after opening it again", after(licenses), after(licenses, second, licenses, licenses))
    }

    private companion object {
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")

        /** The whole line of the renderer, with the indentation of a statement that no condition stands before. */
        const val REPORTS_TAP = "            node.onClick?.let { intent -> setOnClickListener { onIntent(intent) } }"
        val LIMIT = Regex("""(?i)maxLines|setLines|singleLine|ellipsize|maxHeight|horizontallyScrolling""")
    }
}
