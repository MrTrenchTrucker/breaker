package dev.breaker.dictation.ui.screen.about

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * What the About page needs from the code that draws it: a button whose tap arrives, colours, a row side by side, a
 * fresh drawing for new facts. A view needs the platform, so the source is read as text. Each rule reads one member of
 * a file and in it only the words that carry the promise, and is shown to fire on edited copies of the real file. The
 * tap on a box is held by AboutLicencePanelTest, whose rows are boxes.
 */
class AboutRendererRulesTest {

    private val renderer = "render/ScreenRenderer.kt"

    private fun sourceOf(name: String): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui", name)
        assertTrue("about renderer rules: no source at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    /** The member of [text] that begins with [head], up to the next one, without comments and on one line. */
    private fun memberOf(text: String, head: String): String =
        COMMENT.replace(text, "").substringAfter(head, "").split(NEXT_MEMBER).first().replace(SPACES, " ")

    /**
     * The member [head] of the file [name] holds [promise], and the word [once] a single time, so that nothing beside
     * the promise undoes it. Each of [edits] replaces a part of the file that stands in it once, and breaks the rule.
     */
    private fun assertRule(name: String, head: String, promise: Regex, once: String, vararg edits: Pair<String, String>) {
        val source = sourceOf(name)
        fun holds(text: String): Boolean = memberOf(text, head).let { promise.containsMatchIn(it) && it.split(once).size == 2 }
        assertTrue("$name, $head...) must hold: $promise", holds(source))
        for ((part, other) in edits) {
            assertEquals("$name: not exactly once: $part", 1, source.split(part).size - 1)
            assertFalse("$name: '$other' instead of '$part' must be reported", holds(source.replace(part, other)))
        }
    }

    private fun words(text: String): Regex = Regex(Regex.escape(text))

    @Test
    fun `a tap on a button reports the intent of that button, once`() {
        val tap = "view.setOnClickListener { v -> onIntent(pressIntent(node.intent, v)) }"
        assertRule(
            renderer, "private fun kitActionOf(", words("} $tap"), "onIntent(",
            tap to "",
            tap to "if (node.compact) $tap",
            tap to "view.setOnClickListener { onIntent(ScreenIntent.Back) }",
            tap to "$tap\n        view.setOnClickListener { onIntent(ScreenIntent.Back) }",
        )
    }

    /** The text appearance carries a colour of its own, so nothing sets one after the colour of the node. */
    @Test
    fun `a label takes the colour of its node`() {
        val colour = "            setTextColor(theme.argbOf(node.color))\n            textAlignment"
        assertRule(
            renderer, "private fun labelOf(",
            Regex("""setTextColor\(theme\.argbOf\(node\.color\)\)(?!.*setTextAppearance)"""), "setTextColor(",
            colour to "            setTextColor(theme.argbOf(node.color))\n            setTextAppearance(appearanceOf(node.role))\n            textAlignment",
            colour to "            textAlignment",
            colour to "            setTextColor(theme.argbOf(PaletteSlot.TEXT))\n            textAlignment",
        )
    }

    @Test
    fun `a horizontal box lies side by side and any other is a stack`() {
        val way = "orientation = if (node.horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL"
        assertRule(
            renderer, "private fun boxOf(", words(way), "orientation =",
            way to "orientation = LinearLayout.VERTICAL",
            way to "orientation = LinearLayout.HORIZONTAL",
            way to "orientation = if (node.horizontal) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL",
        )
    }

    @Test
    fun `new facts are kept and then drawn`() {
        val end = "state.installRefused)\n        draw()"
        assertRule(
            "screen/about/AboutHostView.kt", "override fun show(", Regex("""state = AboutState\(.*installRefused = state\.installRefused\) draw\(\)"""), "draw()",
            end to "state.installRefused)",
            end to "state.installRefused)\n        if (admin) draw()",
            end to "state.installRefused)\n        // draw()",
        )
    }

    @Test
    fun `a chip has the outline and the word in the colour of its node`() {
        val drawn = "TagPillView(context, node.text, node.color, theme)"
        assertRule(renderer, "private fun viewOf(", words(drawn), "TagPillView(", drawn to "TagPillView(context, node.text, PaletteSlot.TEXT, theme)")
        val slot = "val colour = theme.color(slot).argb"
        assertRule(
            "render/TagPillView.kt", "override fun onDraw(",
            Regex("""val colour = theme\.color\(slot\)\.argb .* paint\.color = colour .* textPaint\.color = colour """), "theme.color(",
            slot to "val colour = theme.color(PaletteSlot.TEXT).argb",
            " paint.color = colour" to " paint.color = theme.color(PaletteSlot.TEXT).argb",
            " textPaint.color = colour" to "",
        )
    }

    private companion object {
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val SPACES = Regex("""\s+""")

        /** The line where the next member of a class begins: four spaces and then a word. */
        val NEXT_MEMBER = Regex("""\n {4}(?=[^ }\n])""")
    }
}
