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
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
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
        val plain = listOf("permissions", "microphone", "overlay", "notifications", "accessibility", "keyboard-tile")
        val pictured = listOf("start-page", "talk", "history", "appearance", "where", "wake", "model", "training", "tile", "move-tile")
        fun block(id: String, rest: List<String>) = (listOf("gap.over", "heading", "gap.under", "why") + rest).map { "howitworks.item.$id.$it" }
        val more = listOf("gap.why.1", "why.1", "gap.why.2", "why.2")
        val blocks = plain.flatMap { block(it, emptyList()) } +
            pictured.flatMap { block(it, (if (it == "wake") more else emptyList()) + listOf("gap.picture", "picture")) }
        assertEquals(listOf("howitworks.titlebar", "howitworks.rule", "howitworks.background") + blocks, nodes.map { it.id })
    }

    @Test
    fun `the gap over a heading is large and the gap under it is small`() {
        fun sizesOf(end: String) = nodes.filterIsInstance<Spacer>().filter { it.id.endsWith(end) }.map { it.size }
        assertEquals(List(16) { Space.L }, sizesOf(".gap.over"))
        assertEquals(List(16) { Space.XS }, sizesOf(".gap.under"))
    }

    @Test
    fun `the words and their order are the title and then each heading with its reason`() {
        val first = listOf(
            "How it works", "Permissions",
            "Breaker needs a few things from your phone first. Only the microphone is needed to switch Breaker on.",
            SetupTexts.HEADING_MICROPHONE, SetupTexts.WHY_MICROPHONE,
            SetupTexts.HEADING_OVERLAY, SetupTexts.WHY_OVERLAY,
            SetupTexts.HEADING_NOTIFICATIONS, SetupTexts.WHY_NOTIFICATIONS,
            SetupTexts.HEADING_ACCESSIBILITY, SetupTexts.WHY_ACCESSIBILITY,
            SetupTexts.HEADING_KEYBOARD_TILE, SetupTexts.WHY_KEYBOARD_TILE.replace(" as the page before.", "."),
        )
        val rest = InfoPages.sections(InfoPage.HOW_IT_WORKS, InfoPlatform.APP).drop(6).flatMap { listOfNotNull(it.title) + it.paragraphs }
        assertEquals(first + rest, nodes.flatMap { it.flatten() }.filterIsInstance<Label>().map { it.text })
    }
}
