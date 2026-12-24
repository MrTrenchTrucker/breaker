package dev.breaker.dictation.ui.screen.howitworks

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import dev.breaker.shared.infopages.InfoSection
import org.junit.Assert.assertEquals
import org.junit.Test

/*
 * The How it works screen draws what the shared source holds: every section, in order, with its picture slot.
 */
class HowItWorksSectionsTest {

    private val shared: List<InfoSection> = InfoPages.sections(InfoPage.HOW_IT_WORKS, InfoPlatform.APP)

    private fun nodesFor(sections: List<InfoSection>): List<Node> = HowItWorksScreen(sections).render().nodes

    /** The ids of the nodes under the title bar, the rule and the background. */
    private fun contentIds(sections: List<InfoSection>): List<String> = nodesFor(sections).drop(3).map { it.id }

    @Test
    fun `one more section is drawn at its place with its heading, paragraphs and picture slot`() {
        val extra = InfoSection("extra", "Extra heading", listOf("First extra.", "Second extra."), "hiw-01-home", "An extra picture.")
        val sections = shared.take(2) + extra + shared.drop(2)
        val ids = contentIds(sections)
        val start = contentIds(shared.take(2)).size
        val own = listOf("gap.over", "heading", "gap.under", "why", "gap.why.1", "why.1", "gap.picture", "picture")
            .map { "howitworks.item.extra.$it" }
        assertEquals(own, ids.subList(start, start + own.size))
        assertEquals(contentIds(shared), ids.filterNot { it.startsWith("howitworks.item.extra.") })
        val texts = nodesFor(sections).filterIsInstance<Label>().map { it.text }
        val at = texts.indexOf("Extra heading")
        assertEquals(listOf("Extra heading", "First extra.", "Second extra."), texts.subList(at, at + 3))
    }

    @Test
    fun `every section of the shared source is on the screen in order`() {
        val expected = shared.flatMap { listOfNotNull(it.title) + it.paragraphs }
        assertEquals(expected, nodesFor(shared).filterIsInstance<Label>().map { it.text })
    }

    @Test
    fun `the ten picture slots are empty boxes, each after the last paragraph of its section`() {
        val nodes = nodesFor(shared)
        val slots = nodes.indices.filter { nodes[it].id.endsWith(".picture") && !nodes[it].id.endsWith(".gap.picture") }
        assertEquals(10, slots.size)
        val pictured = shared.filter { it.picture != null }
        assertEquals(pictured.map { "howitworks.item.${it.id}.picture" }, slots.map { nodes[it].id })
        pictured.zip(slots).forEach { (section, slot) ->
            assertEquals(emptyList<Node>(), (nodes[slot] as Box).children)
            assertEquals("howitworks.item.${section.id}.gap.picture", nodes[slot - 1].id)
            assertEquals(section.paragraphs.last(), (nodes[slot - 2] as Label).text)
        }
    }

    @Test
    fun `a section without a title draws no heading and no gap for it`() {
        val plain = InfoSection("plain", null, listOf("Only text."), null, null)
        assertEquals(listOf("howitworks.item.plain.why"), contentIds(listOf(plain)))
    }

    @Test
    fun `a section without a picture has no slot`() {
        val titled = InfoSection("titled", "A title", listOf("Some text."), null, null)
        assertEquals(
            listOf("gap.over", "heading", "gap.under", "why").map { "howitworks.item.titled.$it" },
            contentIds(listOf(titled)),
        )
    }
}
