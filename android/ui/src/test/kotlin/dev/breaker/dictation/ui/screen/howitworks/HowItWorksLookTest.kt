package dev.breaker.dictation.ui.screen.howitworks

import dev.breaker.dictation.ui.controls.ControlTexts
import dev.breaker.dictation.ui.screen.BackArrow
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.screen.onboarding.SetupTexts
import dev.breaker.dictation.ui.screen.titleBar
import org.junit.Assert.assertEquals
import org.junit.Test

/*
 * The look of the How it works screen, checked on its rendered tree: the title bar the other
 * screens have, with its way back, and the gaps that keep the title, the headings and the
 * reasons apart. The ids are written out, so a changed id or a changed order is reported.
 */
class HowItWorksLookTest {

    private val nodes: List<Node> = HowItWorksScreen().render().nodes

    @Test
    fun `the screen begins with the shared title bar`() {
        assertEquals(titleBar("howitworks", "How it works"), nodes.take(2))
    }

    @Test
    fun `the title bar holds the named back arrow and then the title`() {
        val bar = nodes.first() as Box
        assertEquals(listOf("howitworks.back", "howitworks.title"), bar.children.map { it.id })
        val arrow = bar.children.first() as BackArrow
        assertEquals(ScreenIntent.Back, arrow.intent)
        assertEquals(ControlTexts.BACK_ARROW, arrow.description)
    }

    @Test
    fun `every page has a gap over its heading and a gap under it`() {
        val pages = listOf("MICROPHONE", "OVERLAY", "NOTIFICATIONS", "ACCESSIBILITY", "KEYBOARD_TILE")
        val blocks = pages.flatMap { page ->
            listOf("gap.over", "heading", "gap.under", "why").map { part -> "howitworks.item.$page.$part" }
        }
        assertEquals(listOf("howitworks.titlebar", "howitworks.rule", "howitworks.background") + blocks, nodes.map { it.id })
    }

    @Test
    fun `the gap over a heading is large and the gap under it is small`() {
        val sizes = nodes.filterIsInstance<Spacer>().map { it.id.substringAfterLast('.') to it.size }
        assertEquals(List(5) { listOf("over" to Space.L, "under" to Space.XS) }.flatten(), sizes)
    }

    @Test
    fun `the words and their order are the title and then each heading with its reason`() {
        assertEquals(
            listOf(
                "How it works",
                SetupTexts.HEADING_MICROPHONE, SetupTexts.WHY_MICROPHONE,
                SetupTexts.HEADING_OVERLAY, SetupTexts.WHY_OVERLAY,
                SetupTexts.HEADING_NOTIFICATIONS, SetupTexts.WHY_NOTIFICATIONS,
                SetupTexts.HEADING_ACCESSIBILITY, SetupTexts.WHY_ACCESSIBILITY,
                SetupTexts.HEADING_KEYBOARD_TILE, SetupTexts.WHY_KEYBOARD_TILE,
            ),
            nodes.flatMap { it.flatten() }.filterIsInstance<Label>().map { it.text },
        )
    }
}
