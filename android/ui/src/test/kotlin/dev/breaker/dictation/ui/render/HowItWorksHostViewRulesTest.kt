package dev.breaker.dictation.ui.render

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The How it works host, pinned as text, the way the other render source rules are.
 *
 * The real file must meet every rule, and each rule is shown to fire on an edited copy of it.
 * An edit fails by name when its text is not there exactly once.
 */
class HowItWorksHostViewRulesTest {

    private val host: String by lazy {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/screen/howitworks/HowItWorksHostView.kt")
        assertTrue("how it works host rules: no source at ${file.absolutePath}", file.isFile)
        file.readText()
    }

    /** The named problems with the host in [text]; an empty list means every rule holds. */
    private fun problemsIn(text: String): List<String> {
        val code = COMMENT.replace(text, "").replace(SPACES, " ")
        return listOfNotNull(
            "the host does not pass its own intent handler to the renderer"
                .takeUnless { code.contains("renderer.render(screen.render(), theme, ::onIntent)") },
            "the host does not hand the back arrow to the activity"
                .takeUnless { code.contains("if (intent == ScreenIntent.Back) (context as? Activity)?.onBackPressed()") },
            "the host does not open its padding for the full-width rule"
                .takeUnless { code.contains("init { openForBleed() ") },
        )
    }

    /** [text] with [part] replaced by [other]; fails by name when [part] is not exactly once in [text]. */
    private fun replaceOnce(text: String, part: String, other: String): String {
        assertEquals("how it works host rules: not exactly once: $part", 1, text.split(part).size - 1)
        return text.replace(part, other)
    }

    private fun assertOnly(problem: String, text: String) = assertEquals(listOf(problem), problemsIn(text))

    @Test
    fun `the real How it works host meets every rule`() {
        assertEquals(emptyList<String>(), problemsIn(host))
    }

    @Test
    fun `a host that drops every intent is reported`() {
        assertOnly("the host does not pass its own intent handler to the renderer", replaceOnce(host, "theme, ::onIntent)", "theme, {})"))
    }

    @Test
    fun `a host that drops the back arrow is reported`() {
        val call = "(context as? Activity)?.onBackPressed()"
        assertOnly("the host does not hand the back arrow to the activity", replaceOnce(host, call, "Unit"))
        assertOnly("the host does not hand the back arrow to the activity", replaceOnce(host, call, "Unit // $call"))
    }

    @Test
    fun `a host that keeps its padding closed is reported`() {
        assertOnly(
            "the host does not open its padding for the full-width rule",
            replaceOnce(host, "        openForBleed()\n", "        isFillViewport = true\n"),
        )
    }

    private companion object {
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val SPACES = Regex("""\s+""")
    }
}
