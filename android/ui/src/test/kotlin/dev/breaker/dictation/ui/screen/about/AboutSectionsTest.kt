package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import dev.breaker.shared.infopages.InfoSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Where the sections of the shared source and the server's facts stand on the About screen. The ids and the
 * words are written out, so a changed order or a changed word is reported.
 */
class AboutSectionsTest {

    private val shared: List<InfoSection> = InfoPages.sections(InfoPage.ABOUT, InfoPlatform.APP)

    private fun nodesOf(screen: AboutScreen, state: AboutState = AboutState()): List<Node> = screen.render(state).nodes

    private fun section(id: String, vararg paragraphs: String) = InfoSection(id, null, paragraphs.toList(), null, null)

    /** The ids under the title bar, the rule, the background and the gap under the bar. */
    private fun contentIds(nodes: List<Node>): List<String> = nodes.drop(4).map { it.id }

    private fun serverTexts(server: AboutServer?): List<String> {
        val screen = AboutScreen()
        screen.server = server
        return nodesOf(screen).filterIsInstance<Label>().filter { it.id.startsWith("about.server.") }.map { it.text }
    }

    @Test
    fun `what and privacy come first, then the live rows, then every other section in file order`() {
        val sections = listOf(
            section("added", "An added part."),
            section("privacy", "Private."),
            section("engines", "Engines."),
            section("what", "What it is."),
            section("share", "Share.", "A link."),
        )
        val screen = AboutScreen(sections = sections)
        screen.server = AboutServer("host", true, null)
        assertEquals(
            listOf(
                "about.line1", "about.line2", "about.server.address", "about.server.state", "about.gap.rows",
                "about.check", "about.gap.more", "about.section.added", "about.section.engines",
                "about.section.share", "about.section.share.1",
            ),
            contentIds(nodesOf(screen, AboutState(admin = true))),
        )
    }

    @Test
    fun `every section of the shared source is on the screen`() {
        val texts = nodesOf(AboutScreen()).filterIsInstance<Label>().map { it.text }
        for (part in shared) {
            for (paragraph in part.paragraphs) assertTrue("${part.id} is not on the screen: $paragraph", paragraph in texts)
        }
    }

    @Test
    fun `the later sections have the colours of the website`() {
        val labels = nodesOf(AboutScreen()).filterIsInstance<Label>().filter { it.id.startsWith("about.section.") }
        assertEquals(
            listOf(PaletteSlot.TEXT_MUTED, PaletteSlot.TEXT, PaletteSlot.TEXT_MUTED, PaletteSlot.TEXT),
            labels.map { it.color },
        )
    }

    @Test
    fun `a section with a title shows its heading`() {
        val titled = InfoSection("extra", "Extra heading", listOf("Extra text."), null, null)
        val screen = AboutScreen(sections = listOf(titled))
        val labels = nodesOf(screen).filterIsInstance<Label>().filter { it.id.startsWith("about.section.") }
        assertEquals(listOf("Extra heading", "Extra text."), labels.map { it.text })
    }

    @Test
    fun `the server lines say the address, the state and the version`() {
        assertEquals(
            listOf("Server address: https://h.example", "Connected", "Server version: v1.2"),
            serverTexts(AboutServer("https://h.example", true, "v1.2")),
        )
        assertEquals(listOf("Server address: h", "Not connected"), serverTexts(AboutServer("h", false, null)))
        assertEquals(listOf("Server address: h", "Checking the connection..."), serverTexts(AboutServer("h", null, " ")))
    }

    @Test
    fun `without an address there is no server line`() {
        assertEquals(emptyList<String>(), serverTexts(null))
        assertEquals(emptyList<String>(), serverTexts(AboutServer(null, true, "v1")))
        assertEquals(emptyList<String>(), serverTexts(AboutServer("  ", true, "v1")))
    }
}
