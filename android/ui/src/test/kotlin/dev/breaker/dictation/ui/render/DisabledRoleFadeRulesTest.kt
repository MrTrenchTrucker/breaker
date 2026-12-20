package dev.breaker.dictation.ui.render

import dev.breaker.dictation.ui.gate.MAIN_SOURCES
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The disabled look of the raised, danger and outlined buttons, checked on source text the way the other kit
 * rules are checked. A disabled button draws its role colour faded, as the enabled button draws it, at the
 * faded share; the flat look is drawn only in the else branch of the enabled test; and the screen sets the
 * view's enabled state from the node, so a disabled button takes no press. Each rule first runs on short
 * made-up samples, then on the real files read from the main tree. A file that cannot be found is a violation.
 */
class DisabledRoleFadeRulesTest {

    private val RAISED = "render/controls/Button3dView.kt"
    private val OUTLINED = "render/controls/OutlinedButtonView.kt"
    private val PALETTE = "controls/ControlsPalette.kt"
    private val RENDERER = "render/ScreenRenderer.kt"

    private fun assertFires(what: String, problems: List<String>, part: String) =
        assertTrue("render: faded: $what must be reported with '$part', got $problems", problems.any { it.contains(part) })

    private fun assertQuiet(what: String, problems: List<String>) =
        assertEquals("render: faded: $what must not be reported", emptyList<String>(), problems)

    /** The text of the real file at [path], read from the main tree. */
    private fun realFile(path: String): String {
        val text = MAIN_SOURCES.toMap()[path]
        assertTrue("render: faded: $path could not be read from the main tree", text != null)
        return text ?: ""
    }

    private fun codeOf(text: String): String = withoutCommentsAndStrings(text)

    /** The lines of the class-level member whose header line holds [header], up to its closing brace. */
    private fun memberText(code: String, header: String): String {
        val lines = code.lines()
        val start = lines.indexOfFirst { it.contains(header) }
        return if (start < 0) "" else lines.drop(start + 1).takeWhile { it != "    }" }.joinToString("\n")
    }

    private val FADED_ROLE_PAINT = Regex("""paint\.color\s*=\s*ControlsPalette\.partColor\(\s*facePart\(\)\s*,\s*theme\s*,\s*faded\s*=\s*true\s*\)""")
    private val FADED_ACCENT_PAINT = Regex("""paint\.color\s*=\s*ControlsPalette\.partColor\(\s*ControlPart\.OUTLINE_ACCENT\s*,\s*theme\s*,\s*faded\s*=\s*true\s*\)""")
    private val GREY_SURFACE = Regex("""ControlPart\.FACE_SURFACE\b""")
    private val GREY_OUTLINE = Regex("""ControlPart\.OUTLINE\b""")
    private val FADE_BODY = Regex("""scaledAlpha\(\s*\w+\s*,\s*ControlsFactors\.DISABLED_ALPHA\s*\)""")
    private val PRESSABLE = Regex("""isEnabled\s*=\s*true""")

    // ---- Rule (i): the raised and danger buttons draw the role face faded when disabled ----

    private fun raisedFlatProblems(text: String): List<String> {
        val flat = memberText(codeOf(text), "private fun drawFlat(")
        return listOfNotNull(
            "the flat look is missing drawFlat".takeIf { flat.isEmpty() },
            "the flat look does not draw the role face faded in both the fill and the outline"
                .takeIf { FADED_ROLE_PAINT.findAll(flat).count() < 2 },
            "the flat look draws the grey surface fill".takeIf { GREY_SURFACE.containsMatchIn(flat) },
            "the flat look draws the muted outline".takeIf { GREY_OUTLINE.containsMatchIn(flat) },
        )
    }

    private val RAISED_FLAT = "    private fun drawFlat(canvas: Canvas, w: Float, h: Float) {\n" +
        "        val parts = ControlsGeometry.disabled(w, h)\n" +
        "        paint.color = ControlsPalette.partColor(facePart(), theme, faded = true)\n" +
        "        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)\n" +
        "        paint.color = ControlsPalette.partColor(facePart(), theme, faded = true)\n" +
        "        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)\n" +
        "        drawLabel(canvas, w, parts.labelTop, ControlPart.LABEL_DISABLED)\n" +
        "    }\n"

    /** A failure means a disabled raised or danger button draws the grey surface and the muted outline instead of its role colour. */
    @Test
    fun `a disabled raised or danger button draws its role face faded in the fill and the outline`() {
        assertFires(
            "the fill in the grey surface",
            raisedFlatProblems(RAISED_FLAT.replaceFirst("facePart(), theme, faded = true", "ControlPart.FACE_SURFACE, theme")),
            "grey surface",
        )
        assertFires(
            "the outline in the muted colour",
            raisedFlatProblems(RAISED_FLAT.replace("paint.color = ControlsPalette.partColor(facePart(), theme, faded = true)\n        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)\n        drawLabel", "paint.color = ControlsPalette.partColor(ControlPart.OUTLINE, theme)\n        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)\n        drawLabel")),
            "muted outline",
        )
        assertFires(
            "the faded colour without the role face",
            raisedFlatProblems(RAISED_FLAT.replace("facePart(), theme, faded = true", "ControlPart.FACE, theme")),
            "role face faded",
        )
        assertFires("no flat look at all", raisedFlatProblems("    override fun onDraw(canvas: Canvas) {\n    }\n"), "missing drawFlat")
        assertQuiet("the role face faded as written", raisedFlatProblems(RAISED_FLAT))
        assertQuiet("the real raised button", raisedFlatProblems(realFile(RAISED)))
    }

    // ---- Rule (ii): the outlined button draws the accent outline faded when disabled ----

    private fun outlinedFlatProblems(text: String): List<String> {
        val flat = memberText(codeOf(text), "private fun drawFlat(")
        return listOfNotNull(
            "the flat look is missing drawFlat".takeIf { flat.isEmpty() },
            "the flat look does not draw the accent outline faded".takeUnless { FADED_ACCENT_PAINT.containsMatchIn(flat) },
            "the flat look draws the muted outline".takeIf { GREY_OUTLINE.containsMatchIn(flat) },
            "the flat look does not keep the surface fill".takeUnless { GREY_SURFACE.containsMatchIn(flat) },
        )
    }

    private val OUTLINED_FLAT = "    private fun drawFlat(canvas: Canvas, w: Float, h: Float) {\n" +
        "        val parts = ControlsGeometry.disabled(w, h)\n" +
        "        paint.color = ControlsPalette.partColor(ControlPart.FACE_SURFACE, theme)\n" +
        "        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)\n" +
        "        paint.color = ControlsPalette.partColor(ControlPart.OUTLINE_ACCENT, theme, faded = true)\n" +
        "        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)\n" +
        "        drawLabel(canvas, w, parts.labelTop, ControlPart.LABEL_DISABLED)\n" +
        "    }\n"

    /** A failure means a disabled move button draws the muted outline instead of the accent outline it keeps when enabled. */
    @Test
    fun `a disabled outlined button draws its accent outline faded`() {
        assertFires(
            "the outline in the muted colour",
            outlinedFlatProblems(OUTLINED_FLAT.replace("ControlPart.OUTLINE_ACCENT, theme, faded = true", "ControlPart.OUTLINE, theme")),
            "accent outline faded",
        )
        assertFires(
            "the accent outline at full colour",
            outlinedFlatProblems(OUTLINED_FLAT.replace("ControlPart.OUTLINE_ACCENT, theme, faded = true", "ControlPart.OUTLINE_ACCENT, theme")),
            "accent outline faded",
        )
        assertQuiet("the accent outline faded as written", outlinedFlatProblems(OUTLINED_FLAT))
        assertQuiet("the real outlined button", outlinedFlatProblems(realFile(OUTLINED)))
    }

    // ---- Rule (iii): the palette fades by the disabled share and leaves the enabled colour alone ----

    private fun paletteProblems(text: String): List<String> {
        val code = codeOf(text)
        val fade = memberText(code, "fun partColor(")
        return listOfNotNull(
            "the palette has no faded parameter".takeUnless { code.contains("faded: Boolean = false") },
            "the palette fades without the disabled share".takeUnless { FADE_BODY.containsMatchIn(fade) },
        )
    }

    /** A failure means a faded colour keeps its full alpha, so a disabled button draws the full role colour. */
    @Test
    fun `the palette fades a colour by the disabled share only when asked`() {
        assertFires(
            "the fade removed",
            paletteProblems("    fun partColor(part: ControlPart, theme: Theme, faded: Boolean = false): Int {\n        return base(part, theme)\n    }\n"),
            "disabled share",
        )
        assertFires(
            "no faded parameter",
            paletteProblems("    fun partColor(part: ControlPart, theme: Theme): Int {\n        return base(part, theme)\n    }\n"),
            "faded parameter",
        )
        assertQuiet(
            "the fade as written",
            paletteProblems("    fun partColor(part: ControlPart, theme: Theme, faded: Boolean = false): Int {\n        val colour = base(part, theme)\n        return if (faded) scaledAlpha(colour, ControlsFactors.DISABLED_ALPHA) else colour\n    }\n"),
        )
        assertQuiet("the real palette", paletteProblems(realFile(PALETTE)))
    }

    // ---- Rule (iv): a disabled view is not pressable ----

    private fun pressableProblems(text: String): List<String> {
        val body = memberText(codeOf(text), "private fun kitActionOf(")
        return listOfNotNull(
            "the kit action never sets the enabled state of its view".takeUnless { body.contains("view.isEnabled = node.enabled") },
            "the kit action makes a view pressable whatever its state".takeIf { PRESSABLE.containsMatchIn(body) },
        )
    }

    /** A failure means a disabled button can be tapped, so the faded look would also take a press. */
    @Test
    fun `the kit action takes its enabled state from the node and never forces a view pressable`() {
        assertFires(
            "the enabled state forced on",
            pressableProblems("    private fun kitActionOf(node: Action) {\n        view.isEnabled = true\n    }\n"),
            "pressable",
        )
        assertFires(
            "the enabled state not set",
            pressableProblems("    private fun kitActionOf(node: Action) {\n        view.tag = node.id\n    }\n"),
            "enabled state",
        )
        assertQuiet(
            "the enabled state from the node",
            pressableProblems("    private fun kitActionOf(node: Action) {\n        view.isEnabled = node.enabled\n    }\n"),
        )
        assertQuiet("the real renderer", pressableProblems(realFile(RENDERER)))
    }
}
