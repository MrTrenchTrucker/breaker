package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.TagPill
import dev.breaker.dictation.ui.screen.TypeRole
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

    private fun section(id: String, vararg paragraphs: String, title: String? = null) =
        InfoSection(id, title, paragraphs.toList(), null, null)

    /** The ids under the title bar, the rule, the background and the gap under the bar. */
    private fun contentIds(nodes: List<Node>): List<String> = nodes.drop(4).map { it.id }

    /** The words of the server's rows in the setup card, the state included. */
    private fun serverTexts(server: AboutServer?): List<String> {
        val screen = AboutScreen()
        screen.server = server
        val card = nodeOf<Box>(screen.render(), "about.part.setup")
        val rows = card.children.filter { it.id.startsWith("about.setup.server-") }.flatMap { if (it is Box) it.children else listOf(it) }
        return rows.map { row -> if (row is TagPill) row.text else (row as Label).text }
    }

    @Test
    fun `the parts stand in the order of the layout, whatever the order of the sections`() {
        val sections = listOf(
            section("added", "An added part."),
            section("convoy", "Trucks."),
            section("credits", "Engines.", "More engines.", title = "Credits"),
            section("privacy", "Private.", "Still private."),
            section("what", "What it is."),
        )
        val screen = AboutScreen(sections = sections)
        assertEquals(
            listOf(
                "about.part.intro",
                "about.gap.privacy", "about.part.privacy", "about.part.privacy.1",
                "about.gap.setup", "about.part.setup",
                "about.gap.credits", "about.part.credits.heading", "about.gap.credits.heading", "about.part.credits", "about.part.credits.1",
            ),
            contentIds(nodesOf(screen)).takeWhile { it != "about.gap.buttons" },
        )
        assertEquals("about.part.convoy", nodesOf(screen).last().id)
        for ((id, text) in listOf("about.part.privacy.1" to "Still private.", "about.part.credits.1" to "More engines.")) {
            assertEquals(Label(id, text, TypeRole.BODY, PaletteSlot.TEXT_MUTED), nodeOf<Label>(screen.render(), id))
        }
        assertTrue("a section the layout does not name is not drawn", "An added part." !in wordsOf(screen.render()))
    }

    @Test
    fun `a part without its section leaves no node and no gap`() {
        val left = nodesOf(AboutScreen(sections = listOf(section("what", "What it is.")))).map { it.id }
        val gone = listOf("privacy", "credits", "convoy")
        assertEquals(PAGE_WITHOUT_FACTS.filterNot { id -> gone.any { id == "about.gap.$it" || id == "about.gap.$it.heading" || id.startsWith("about.part.$it") } }, left)
    }

    @Test
    fun `every section of the shared source is on the screen`() {
        val texts = wordsOf(AboutScreen().render())
        for (part in shared) {
            for (paragraph in part.paragraphs) assertTrue("${part.id} is not on the screen: $paragraph", paragraph in texts)
        }
    }

    @Test
    fun `the first paragraph and the convoy line are in the text colour and the others are muted`() {
        val nodes = everyNode(AboutScreen().render()).filter { it.id in listOf("about.part.intro", "about.part.privacy", "about.part.credits", "about.part.convoy") }
        assertEquals(
            listOf(PaletteSlot.TEXT, PaletteSlot.TEXT_MUTED, PaletteSlot.TEXT_MUTED, PaletteSlot.TEXT),
            nodes.map { if (it is LinkedText) it.color else (it as Label).color },
        )
    }

    @Test
    fun `a section with a title shows its heading, and one without shows none`() {
        for (id in listOf("privacy", "credits")) {
            val titled = AboutScreen(sections = listOf(section(id, "Some text.", title = "Some heading"))).render()
            assertEquals("Some heading", nodeOf<Label>(titled, "about.part.$id.heading").text)
            val plain = AboutScreen(sections = listOf(section(id, "Some text."))).render()
            val ids = plain.nodes.map { it.id }
            assertTrue("$id without a title has no heading and no small gap: $ids", ids.none { it.endsWith(".heading") })
            assertEquals("Some text.", nodeOf<Label>(plain, "about.part.$id").text)
        }
    }

    @Test
    fun `the server lines say the version, the address and the state`() {
        assertEquals(
            listOf("Server version: v1.2", "Server address: https://h.example", "Connected"),
            serverTexts(AboutServer("https://h.example", true, "v1.2")),
        )
        assertEquals(listOf("Server address: h", "Not connected"), serverTexts(AboutServer("h", false, null)))
        assertEquals(listOf("Server address: h", "Checking the connection..."), serverTexts(AboutServer("h", null, " ")))
    }

    @Test
    fun `without an address there is no address and no state, and a known version stays`() {
        assertEquals(emptyList<String>(), serverTexts(null))
        assertEquals(emptyList<String>(), serverTexts(AboutServer(null, true, null)))
        assertEquals(listOf("Server version: v1"), serverTexts(AboutServer(null, true, "v1")))
        assertEquals(listOf("Server version: v1"), serverTexts(AboutServer("  ", true, "v1")))
    }
}
