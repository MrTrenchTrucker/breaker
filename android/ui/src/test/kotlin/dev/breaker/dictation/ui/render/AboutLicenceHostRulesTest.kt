package dev.breaker.dictation.ui.render

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About host's licence taps and server facts, pinned as text, because the view needs the platform. Each
 * rule is shown to fire on an edited copy of the real file.
 */
class AboutLicenceHostRulesTest {

    private val host: String by lazy {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/screen/about/AboutHostView.kt")
        assertTrue("about licence host rules: no source at ${file.absolutePath}", file.isFile)
        file.readText()
    }

    private fun problemsIn(text: String): List<String> {
        val code = COMMENT.replace(text, "").replace(SPACES, " ")
        val drops = code.indexOf("if (intent !is ScreenIntent.About) return")
        val licence = code.indexOf("toggled(it, intent.action, ::noticeText)")
        val asks = code.indexOf("AboutIntentHandler.accepts(intent.action, state)")
        return listOfNotNull(
            "a licence tap is not handled between the two guards"
                .takeUnless { drops in 0 until licence && licence < asks },
            "a licence tap does not draw and stop"
                .takeUnless { code.contains("screen.licences = changed draw() return }") },
            "the host does not read the names of the files"
                .takeUnless {
                    code.contains("screen.licences = AboutLicences(shippedNotices())") && code.contains("noticeNames(::assetNames)")
                },
            "the host does not keep and draw the server's facts".takeUnless {
                code.contains("val facts = AboutServer(address, connected, version) ") &&
                    code.contains("screen.server = facts draw()")
            },
            "the host draws again for facts it already holds"
                .takeUnless { code.contains("if (facts == screen.server) return screen.server = facts") },
        )
    }

    private fun replaceOnce(text: String, part: String, other: String): String {
        assertEquals("about licence host rules: not exactly once: $part", 1, text.split(part).size - 1)
        return text.replace(part, other)
    }

    private fun assertOnly(problem: String, part: String, other: String) =
        assertEquals(listOf(problem), problemsIn(replaceOnce(host, part, other)))

    @Test
    fun `the real host meets every rule`() {
        assertEquals(emptyList<String>(), problemsIn(host))
    }

    @Test
    fun `each rule fires on an edited host`() {
        assertOnly("a licence tap is not handled between the two guards", "toggled(it, intent.action, ::noticeText)", "it")
        assertOnly("a licence tap does not draw and stop", "screen.licences = changed", "screen.licences = null")
        assertOnly("the host does not read the names of the files", "noticeNames(::assetNames)", "emptyList()")
        assertOnly("the host does not keep and draw the server's facts", "AboutServer(address, connected, version)", "null")
        assertOnly("the host draws again for facts it already holds", "if (facts == screen.server) return", "")
    }

    private companion object {
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val SPACES = Regex("""\s+""")
    }
}
