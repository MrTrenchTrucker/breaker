package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.controls.ControlTexts
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.BackArrow
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.titleBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The look of the About screen, checked on its rendered tree: the title bar the other screens
 * have, with its way back, and the raised main button of the training page. One button at a time
 * is the main one: the install row while it is offered, else the check row.
 */
class AboutLookTest {

    private fun nodesOf(state: AboutState): List<Node> = AboutScreen().render(state).nodes

    private fun looksOf(state: AboutState): List<Triple<String, KitLook?, Emphasis>> =
        nodesOf(state).filterIsInstance<Action>().map { Triple(it.id, it.kit, it.emphasis) }

    private fun allStates(): List<AboutState> = (0 until 256).map { bits ->
        AboutState(
            admin = (bits and 1) != 0,
            updateAvailable = (bits and 2) != 0,
            installReady = (bits and 4) != 0,
            checking = (bits and 8) != 0,
            installing = (bits and 16) != 0,
            failed = (bits and 32) != 0,
            upToDate = (bits and 64) != 0,
            installRefused = (bits and 128) != 0,
        )
    }

    @Test
    fun `every state begins with the shared title bar`() {
        for (state in allStates()) {
            assertEquals("the title bar in $state", titleBar(AboutNodeIds.SCREEN, AboutTexts.TITLE), nodesOf(state).take(2))
        }
    }

    @Test
    fun `the title bar holds the named back arrow and then the title`() {
        val bar = nodesOf(AboutState()).first() as Box
        assertEquals(listOf("about.back", AboutNodeIds.TITLE), bar.children.map { it.id })
        val arrow = bar.children.first() as BackArrow
        assertEquals(ScreenIntent.Back, arrow.intent)
        assertEquals(ControlTexts.BACK_ARROW, arrow.description)
    }

    @Test
    fun `the check row alone is the raised main button`() {
        assertEquals(
            listOf(Triple(AboutNodeIds.CHECK, KitLook.RAISED, Emphasis.PRIMARY)),
            looksOf(AboutState(admin = true)),
        )
    }

    @Test
    fun `the install row alone is the raised main button`() {
        assertEquals(
            listOf(Triple(AboutNodeIds.INSTALL, KitLook.RAISED, Emphasis.PRIMARY)),
            looksOf(AboutState(updateAvailable = true, installReady = true)),
        )
    }

    @Test
    fun `beside the install row the check row is outlined`() {
        assertEquals(
            listOf(
                Triple(AboutNodeIds.CHECK, KitLook.OUTLINED, Emphasis.SECONDARY),
                Triple(AboutNodeIds.INSTALL, KitLook.RAISED, Emphasis.PRIMARY),
            ),
            looksOf(AboutState(admin = true, updateAvailable = true, installReady = true)),
        )
    }

    @Test
    fun `every state with a row has exactly one raised button`() {
        var withRows = 0
        for (state in allStates()) {
            val looks = looksOf(state)
            if (looks.isEmpty()) continue
            withRows += 1
            assertEquals("raised buttons in $state", 1, looks.count { it.second == KitLook.RAISED })
        }
        assertTrue("the loop must meet states with a row", withRows > 0)
    }

    @Test
    fun `the gaps keep the text, the buttons and the sentence apart`() {
        val nodes = nodesOf(AboutState(admin = true, updateAvailable = true, installReady = true))
        assertEquals(
            listOf(
                "about.titlebar", "about.rule", AboutNodeIds.BACKGROUND, AboutNodeIds.GAP_HEAD,
                AboutNodeIds.LINE_1, AboutNodeIds.LINE_2, AboutNodeIds.GAP_ROWS, AboutNodeIds.CHECK,
                AboutNodeIds.GAP_BETWEEN, AboutNodeIds.INSTALL, AboutNodeIds.GAP_STATUS, AboutNodeIds.STATUS,
                "about.gap.more", "about.section.engines", "about.section.share", "about.section.share.1", "about.section.convoy",
            ),
            nodes.map { it.id },
        )
        assertEquals(listOf(Space.L, Space.L, Space.S, Space.S, Space.L), nodes.filterIsInstance<Spacer>().map { it.size })
    }

    @Test
    fun `the node ids of every state are all different`() {
        for (state in allStates()) {
            val ids = nodesOf(state).map { it.id }
            assertEquals("ids in $state", ids.size, ids.toSet().size)
        }
    }
}
