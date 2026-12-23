package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.CollapsibleText
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.MenuIcon
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Home page as it is on display after a tap and after a redraw.
 *
 * The view draws through [HomeDrawing] and nothing else (HomeHostDrawingGateTest holds that), so these tests drive
 * the same object with the real handler and the real page. A tap finds its control on the page last
 * drawn and hands over the intent that control carries; the facts are the ones the app would answer,
 * and they never name the drawer, the open card or the question.
 */
class HomeDrawingTest {

    private val drawing = HomeDrawing(HomeIntentHandler(HomeScreen()))

    /** The answers of the app; a test changes them between two drawings. */
    private var facts = HomeState(lastTranscript = "one line\n".repeat(40), waitingTakes = 1)

    private var page: Screen = drawing.show(facts)

    /** The Home actions that reached the app, in order. */
    private val asked = mutableListOf<String>()

    private val nodes: List<Node> get() = page.nodes.flatMap { it.flatten() }

    private fun shown(id: String): Boolean = nodes.any { it.id == id }

    private fun redraw() {
        page = drawing.show(facts)
    }

    /** Taps the control [id] on the page; fails when the page does not hold exactly one. */
    private fun tap(id: String) {
        val control = nodes.single { it.id == id }
        val intent = when (control) {
            is Action -> control.intent
            is MenuIcon -> control.intent
            else -> error("home: $id is not a control")
        }
        asked += (intent as ScreenIntent.Home).action
        drawing.handle(intent)
        redraw()
    }

    private fun askToSignOut() {
        tap(HomeNodeIds.MENU)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
    }

    private fun note(): String = nodes.filterIsInstance<Label>().single { it.id == HomeNodeIds.CONFIRM_NOTE }.text

    /** A failure means the question is gone from the page that follows the tap, so nobody can answer it. */
    @Test
    fun `the question stands on the page after the menu and the sign out tap`() {
        assertFalse("home: no question before the tap", shown(HomeNodeIds.CONFIRM_BLOCK))
        tap(HomeNodeIds.MENU)
        assertTrue("home: the menu is open", shown(HomeNodeIds.DRAWER_PANEL))
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        assertTrue("home: the question is on the page", shown(HomeNodeIds.CONFIRM_BLOCK))
        assertTrue("home: with its confirm control", shown(HomeNodeIds.CONFIRM_SIGN_OUT))
        assertTrue("home: with its cancel control", shown(HomeNodeIds.CONFIRM_CANCEL))
        assertFalse("home: the menu is shut", shown(HomeNodeIds.DRAWER_PANEL))
        assertEquals("home: the ask is not a sign-out", listOf(HomeActions.MENU, HomeActions.SIGN_OUT_ASK), asked)
    }

    /** A failure means a redraw the user did not ask for takes the open question away. */
    @Test
    fun `the question stays through every redraw`() {
        askToSignOut()
        val changes = listOf<Pair<String, (HomeState) -> HomeState>>(
            "the focus is back" to { state: HomeState -> state },
            "a new transcript" to { state: HomeState -> state.copy(lastTranscript = "another", lastDictationAt = 7L, switchOn = true) },
            "a line" to { state: HomeState -> state.copy(line = "a line") },
            "a notice" to { state: HomeState -> state.copy(notice = "a notice") },
            "a recording" to { state: HomeState -> state.copy(recording = true) },
        )
        for ((what, change) in changes) {
            facts = change(facts)
            redraw()
            assertTrue("home: the question stays when the page is drawn for $what", shown(HomeNodeIds.CONFIRM_BLOCK))
        }
        assertTrue("home: the line is drawn beside it", shown(HomeNodeIds.LINE))
        assertTrue("home: the notice is drawn beside it", shown(HomeNodeIds.NOTICE))
    }

    /** A failure means Cancel leaves the question on the page, brings it back, or signs out. */
    @Test
    fun `cancel takes the question away and signs nobody out`() {
        askToSignOut()
        tap(HomeNodeIds.CONFIRM_CANCEL)
        assertFalse("home: the question is gone", shown(HomeNodeIds.CONFIRM_BLOCK))
        redraw()
        assertFalse("home: and stays away on a redraw", shown(HomeNodeIds.CONFIRM_BLOCK))
        assertFalse("home: no sign-out reached the app", HomeActions.SIGN_OUT_CONFIRM in asked)
    }

    /** A failure means the confirm control reports something else, or stays for a second sign-out. */
    @Test
    fun `confirm takes the question away and asks for one sign out`() {
        askToSignOut()
        tap(HomeNodeIds.CONFIRM_SIGN_OUT)
        assertFalse("home: the question is gone", shown(HomeNodeIds.CONFIRM_BLOCK))
        facts = facts.copy(sessionLive = false)
        redraw()
        assertFalse("home: and stays away when the session has ended", shown(HomeNodeIds.CONFIRM_BLOCK))
        assertFalse("home: no control for a second sign-out", shown(HomeNodeIds.CONFIRM_SIGN_OUT))
        assertEquals("home: one sign-out reached the app", 1, asked.count { it == HomeActions.SIGN_OUT_CONFIRM })
    }

    /** A failure means a question without a session stays on the page, or opens again without a tap. */
    @Test
    fun `the question closes when the session ends and a later sign-in does not open it again`() {
        askToSignOut()
        facts = facts.copy(sessionLive = false)
        redraw()
        assertFalse("home: the question is gone with the session", shown(HomeNodeIds.CONFIRM_BLOCK))
        facts = facts.copy(sessionLive = true)
        redraw()
        assertFalse("home: nobody asked again", shown(HomeNodeIds.CONFIRM_BLOCK))
        tap(HomeNodeIds.TOGGLE)
        assertFalse("home: another tap does not bring it back", shown(HomeNodeIds.CONFIRM_BLOCK))
        askToSignOut()
        assertTrue("home: a new ask opens it", shown(HomeNodeIds.CONFIRM_BLOCK))
    }

    /** A failure means the view is not told to bring the question into sight, or is told at every redraw. */
    @Test
    fun `the question opens with one drawing and not with the redraws after it`() {
        assertFalse("home: nothing opened before the tap", drawing.questionOpened)
        tap(HomeNodeIds.MENU)
        assertFalse("home: the menu is not the question", drawing.questionOpened)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        assertTrue("home: the question opened with this drawing", drawing.questionOpened)
        redraw()
        assertFalse("home: a redraw is not an opening", drawing.questionOpened)
        tap(HomeNodeIds.TOGGLE)
        assertFalse("home: another tap is not an opening", drawing.questionOpened)
        askToSignOut()
        assertTrue("home: a new tap on Sign out brings it back into sight", drawing.questionOpened)
        tap(HomeNodeIds.CONFIRM_CANCEL)
        assertFalse("home: a shut question has not opened", drawing.questionOpened)
    }

    /** A failure means a question that opened as the session ended moves the page. */
    @Test
    fun `a question the end of the session shuts has not opened`() {
        tap(HomeNodeIds.MENU)
        facts = facts.copy(sessionLive = false)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        assertFalse("home: no question without a session", shown(HomeNodeIds.CONFIRM_BLOCK))
        assertFalse("home: and nothing to bring into sight", drawing.questionOpened)
    }

    /** A failure means the open question warns about a count that is not the one the app has. */
    @Test
    fun `the note on the page follows the count of waiting takes`() {
        askToSignOut()
        assertTrue("home: one take waits, got ${note()}", note().contains(" 1 dictation is not on the server."))
        facts = facts.copy(waitingTakes = 3)
        redraw()
        assertTrue("home: three takes wait, got ${note()}", note().contains(" 3 dictations are not on the server."))
        facts = facts.copy(waitingTakes = 0)
        redraw()
        assertEquals("home: no take waits", "Your history stays on this phone.", note())
    }

    /** A failure means a redraw shuts the menu or folds the card, or the view reads the menu wrongly. */
    @Test
    fun `an open menu and an open card stay through a redraw`() {
        tap(HomeNodeIds.TOGGLE)
        redraw()
        assertTrue("home: the card stays open", nodes.filterIsInstance<CollapsibleText>().single().opened)
        tap(HomeNodeIds.MENU)
        redraw()
        assertTrue("home: the menu stays open", shown(HomeNodeIds.DRAWER_PANEL))
        assertTrue("home: the state says the menu is open", drawing.state.menuOpen)
        tap(HomeNodeIds.DRAWER_HISTORY)
        assertFalse("home: the menu shuts with its item", shown(HomeNodeIds.DRAWER_PANEL))
        assertFalse("home: the state says the menu is shut", drawing.state.menuOpen)
        assertTrue("home: the card stays open beside it", nodes.filterIsInstance<CollapsibleText>().single().opened)
    }

    /** A failure means the app can open or shut a part of the page the taps own. */
    @Test
    fun `the facts of the app do not open the parts the taps own`() {
        facts = facts.copy(menuOpen = true, opened = true, confirmSignOut = true, notice = "a notice")
        redraw()
        assertFalse("home: no menu", shown(HomeNodeIds.DRAWER_PANEL))
        assertFalse("home: no question", shown(HomeNodeIds.CONFIRM_BLOCK))
        assertFalse("home: a folded card", nodes.filterIsInstance<CollapsibleText>().single().opened)
        assertEquals("home: the notice is the one given", "a notice", drawing.notice())
    }
}
