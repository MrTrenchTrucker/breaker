package dev.breaker.dictation.ui.render

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The About host's licence taps, its long licence texts and server facts, pinned as text, because the view needs the platform. Each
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
        val licence = code.indexOf("if (AboutActions.isLicence(intent.action)) { changeLicences(intent.action) return }")
        val asks = code.indexOf("AboutIntentHandler.accepts(intent.action, state)")
        return listOfNotNull(
            "a licence tap is not handled between the two guards"
                .takeUnless { drops in 0 until licence && licence < asks },
            "a licence file is not read away from the main thread"
                .takeUnless { code.contains("thread { val changed = toggled(held, action, ::noticeText) post { if (changed != null") },
            "a licence tap does not draw, or draws over a later list"
                .takeUnless { code.contains("&& screen.licences === held) { screen.licences = changed draw() }") },
            "a drawing does not place the later pieces of a long text"
                .takeUnless { code.contains("setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb) placePieces(rendered) }") },
            "a new drawing starts a long text again"
                .takeUnless { code.contains("pieces?.takeIf { it.labels == labels } ?: GrowingColumnView(") },
            "the later pieces do not stand under the first"
                .takeUnless { code.contains("column.addView(held, column.indexOfChild(first) + 1)") },
            "the host changes the licenses without a tap".takeUnless { code.split("screen.licences = ").size == 2 },
            "the host does not read a license from the notices folder".takeUnless { code.contains(OPEN_CALL) },
            "a license that cannot be read is not answered with nothing"
                .takeUnless { code.contains(".bufferedReader().use { it.readText() } } catch (e: Exception) { null }") },
            "the host lists the notices folder".takeIf { code.contains("assets.list(") },
            "the host keeps license names of its own".takeIf { OWN_NAMES.containsMatchIn(code.replace(OPEN_CALL, "")) },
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
        assertOnly("a licence tap is not handled between the two guards", "changeLicences(intent.action)", "draw()")
        assertOnly("a licence file is not read away from the main thread", "        thread {\n", "        run {\n")
        assertOnly("a licence tap does not draw, or draws over a later list", "screen.licences = changed", "screen.licences = null")
        assertOnly("a licence tap does not draw, or draws over a later list", " && screen.licences === held", "")
        assertOnly("a drawing does not place the later pieces of a long text", "        placePieces(rendered)\n", "")
        assertOnly("a new drawing starts a long text again", "pieces?.takeIf { it.labels == labels } ?: ", "")
        assertOnly("the later pieces do not stand under the first", "column.indexOfChild(first) + 1", "0")
        assertOnly("the host changes the licenses without a tap", "        openForBleed()\n", "        screen.licences = AboutLicences(open = true)\n")
        assertOnly("the host does not read a license from the notices folder", OPEN_CALL, "null")
        assertOnly("a license that cannot be read is not answered with nothing", "catch (e: Exception)", "catch (e: IllegalStateException)")
        assertOnly("the host lists the notices folder", OPEN_CALL, "$OPEN_CALL; context.assets.list(NOTICES_FOLDER)")
        for (names in listOf("val names: List<String>", "val names = listOf(first)", "val first = \"LICENSE\"", "val first = \"licenses/a.txt\"")) {
            assertOnly("the host keeps license names of its own", OPEN_CALL, "$OPEN_CALL; $names")
        }
        assertOnly("the host does not keep and draw the server's facts", "AboutServer(address, connected, version)", "null")
        assertOnly("the host draws again for facts it already holds", "if (facts == screen.server) return", "")
    }

    private companion object {
        const val OPEN_CALL = "context.assets.open(\"\$NOTICES_FOLDER/\$name\")"

        /** A list of names, or the name of a license file: the rows and their files come from the shared layout. */
        val OWN_NAMES = Regex("""List<String>|listOf\(|noticeNames|"(LICENSE|NOTICE|licenses/)""")
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val SPACES = Regex("""\s+""")
    }
}
