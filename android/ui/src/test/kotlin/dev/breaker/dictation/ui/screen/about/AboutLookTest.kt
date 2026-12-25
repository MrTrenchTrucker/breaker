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
 * is the main one: the install row while it is offered, else the check row. It stands in the
 * setup card, and every other button of the page is outlined.
 */
class AboutLookTest {

    private fun nodesOf(state: AboutState): List<Node> = AboutScreen().render(state).nodes

    private fun looksOf(state: AboutState): List<Triple<String, KitLook?, Emphasis>> =
        updaterRows(AboutScreen().render(state)).map { Triple(it.id, it.kit, it.emphasis) }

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
            val screen = AboutScreen().render(state)
            val raised = everyNode(screen).filterIsInstance<Action>().filter { it.kit == KitLook.RAISED }
            val hasRow = updaterRows(screen).isNotEmpty()
            if (hasRow) withRows += 1
            assertEquals("raised buttons in $state", if (hasRow) 1 else 0, raised.size)
            val card = nodeOf<Box>(screen, "about.part.setup")
            assertTrue("the raised button of $state must stand in the setup card", card.children.containsAll(raised))
        }
        assertTrue("the loop must meet states with a row", withRows > 0)
    }

    @Test
    fun `the gaps keep the text, the buttons and the sentence apart`() {
        val state = AboutState(admin = true, updateAvailable = true, installReady = true)
        val nodes = nodesOf(state)
        assertEquals("the rows stand in the card and add nothing to the page", PAGE_WITHOUT_FACTS, nodes.map { it.id })
        val card = nodeOf<Box>(AboutScreen().render(state), "about.part.setup")
        assertEquals(listOf("about.setup.title", AboutNodeIds.CHECK, AboutNodeIds.INSTALL, AboutNodeIds.STATUS), card.children.map { it.id })
        assertEquals("the card keeps its children apart", Space.S, card.gap)
        val aroundTheCard = listOf("about.gap.setup", "about.gap.credits")
        assertEquals(listOf(Space.L, Space.L), nodes.filterIsInstance<Spacer>().filter { it.id in aroundTheCard }.map { it.size })
    }

    @Test
    fun `the node ids of every state are all different`() {
        for (state in allStates()) {
            val screen = AboutScreen(versionName = "1.0.0", versionCode = 100L)
            screen.server = AboutServer("host", true, "1.0.0")
            val closed = everyNode(screen.render(state)).map { it.id }
            assertEquals("ids in $state", closed.size, closed.toSet().size)
            screen.linkFailed = true
            screen.licences = AboutLicences(open = true, shown = "NOTICE", text = "t")
            val open = everyNode(screen.render(state)).map { it.id }
            assertEquals("ids with the panel open in $state", open.size, open.toSet().size)
            assertEquals("the sentence, the open text and eleven rows with their titles and lines", closed.size + 35, open.size)
        }
    }
}
