package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.screen.Action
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
 * Sign out on a phone that holds a session the server refuses. The session is stored and not live, and the sign-out is
 * the way to clear it, so the row, the question and the note must work as they do for a live one. The page is drawn
 * through [HomeDrawing] with the real handler, the way the view draws it.
 */
class HomeStoredSessionTest {

    private val drawing = HomeDrawing(HomeIntentHandler(HomeScreen()))

    /** The answers of the app; a test changes them between two drawings. */
    private var facts = HomeState(sessionLive = false, accountStored = true)

    private var page: Screen = drawing.show(facts)

    private val stays = "Your history stays on this phone."
    private val history = "Your history stays on this phone until the next sign-in, which deletes it."
    private val oneDeleted = " 1 dictation is not on the server. This phone does not know whose it is, so it is deleted with the sign-out."
    private val threeDeleted = " 3 dictations are not on the server. This phone does not know whose they are, so they are deleted with the sign-out."
    private val fourDeleted = " 4 dictations are not on the server. This phone does not know whose they are, so they are deleted with the sign-out."
    private val recording = " The recording that waits for another try is deleted."

    private fun nodesOf(screen: Screen): List<Node> = screen.nodes.flatMap { it.flatten() }

    private fun shown(id: String): Boolean = nodesOf(page).any { it.id == id }

    private fun redraw() {
        page = drawing.show(facts)
    }

    /** Taps the control [id] on the page; fails when the page does not hold exactly one. */
    private fun tap(id: String) {
        val intent: ScreenIntent = when (val control = nodesOf(page).single { it.id == id }) {
            is Action -> control.intent
            is MenuIcon -> control.intent
            else -> error("home: $id is not a control")
        }
        drawing.handle(intent)
        redraw()
    }

    /** The sign-out row of the open drawer drawn for [state], or null when there is none. */
    private fun rowOf(state: HomeState): Action? =
        nodesOf(HomeScreen().render(state.copy(menuOpen = true))).filterIsInstance<Action>().firstOrNull { it.id == HomeNodeIds.DRAWER_SIGN_OUT }

    private fun note(unowned: Int?, waiting: Int = 0, kept: Boolean = false): String {
        val state = HomeState(
            sessionLive = false,
            accountStored = true,
            confirmSignOut = true,
            unownedTakes = unowned,
            waitingTakes = waiting,
            recordingKept = kept,
        )
        return nodesOf(HomeScreen().render(state)).filterIsInstance<Label>().single { it.id == HomeNodeIds.CONFIRM_NOTE }.text
    }

    /** A failure means a phone with a refused session offers no way to clear it. */
    @Test
    fun `a stored session that is not live has the sign out row of a live one`() {
        tap(HomeNodeIds.MENU)
        val row = nodesOf(page).filterIsInstance<Action>().singleOrNull { it.id == HomeNodeIds.DRAWER_SIGN_OUT }
        assertEquals("home: the row's word", "Sign out", row?.text)
        assertEquals("home: the row asks first", ScreenIntent.Home(HomeActions.SIGN_OUT_ASK), row?.intent)
        assertEquals("home: the row of a live session", rowOf(HomeState(sessionLive = true)), row)
    }

    /** A failure means the row is there and the question it opens is gone at the next drawing. */
    @Test
    fun `the question opens for a stored session and stays through two redraws`() {
        tap(HomeNodeIds.MENU)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        assertTrue("home: the question is on the page", shown(HomeNodeIds.CONFIRM_BLOCK))
        assertTrue("home: the view is told to bring it into sight", drawing.questionOpened)
        repeat(2) {
            redraw()
            assertTrue("home: the question stays through a redraw", shown(HomeNodeIds.CONFIRM_BLOCK))
            assertTrue("home: with its confirm control", shown(HomeNodeIds.CONFIRM_SIGN_OUT))
        }
    }

    /** A failure means a refusal that comes while the question is open takes the question away. */
    @Test
    fun `the question stays when a live session is refused and stays stored`() {
        facts = HomeState(sessionLive = true, accountStored = true)
        redraw()
        tap(HomeNodeIds.MENU)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        facts = facts.copy(sessionLive = false)
        redraw()
        assertTrue("home: the question stays after the refusal", shown(HomeNodeIds.CONFIRM_BLOCK))
    }

    /** A failure means a sign-out is offered with nothing left to clear. */
    @Test
    fun `the question and the row go when nothing is stored`() {
        tap(HomeNodeIds.MENU)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        facts = facts.copy(accountStored = false)
        redraw()
        assertFalse("home: the question is gone", shown(HomeNodeIds.CONFIRM_BLOCK))
        tap(HomeNodeIds.MENU)
        assertTrue("home: the menu is open", shown(HomeNodeIds.DRAWER_PANEL))
        assertFalse("home: the row is gone", shown(HomeNodeIds.DRAWER_SIGN_OUT))
        facts = facts.copy(accountStored = true)
        redraw()
        assertFalse("home: nobody asked again", shown(HomeNodeIds.CONFIRM_BLOCK))
    }

    /** A failure means the row follows one of the two facts only. */
    @Test
    fun `the row is there for a live or a stored session and for nothing else`() {
        assertEquals("home: neither", null, rowOf(HomeState(sessionLive = false, accountStored = false)))
        assertEquals("home: live alone", "Sign out", rowOf(HomeState(sessionLive = true, accountStored = false))?.text)
        assertEquals("home: stored alone", "Sign out", rowOf(HomeState(sessionLive = false, accountStored = true))?.text)
        assertEquals("home: both", "Sign out", rowOf(HomeState(sessionLive = true, accountStored = true))?.text)
    }

    /** A failure means the note is silent about takes the sign-out deletes, or says that they stay. */
    @Test
    fun `the note names the takes that go because nobody knows whose they are`() {
        assertEquals("home: everybody is known", stays, note(null))
        assertEquals("home: none", history, note(0))
        assertEquals("home: a negative count is none", history, note(-1))
        assertEquals("home: one", history + oneDeleted, note(1))
        assertEquals("home: three", history + threeDeleted, note(3))
        assertEquals("home: four", history + fourDeleted, note(4))
    }

    /** A failure means the two sentences about takes stand side by side, or the recording is out of its place. */
    @Test
    fun `the note says one thing about takes and ends with the recording`() {
        assertEquals("home: a recording alone", history + recording, note(0, kept = true))
        assertEquals("home: one and a recording", history + oneDeleted + recording, note(1, kept = true))
        assertEquals("home: four and a recording", history + fourDeleted + recording, note(4, kept = true))
        assertEquals("home: the deletion stands in place of the waiting", history + threeDeleted, note(3, waiting = 3))
    }

    /** A failure means the count of none is taken for a phone that knows its owner, or the other way round. */
    @Test
    fun `a phone that knows its owner says that the history stays and names what waits`() {
        assertEquals("home: with a recording", stays + recording, note(null, kept = true))
        val waiting = nodesOf(HomeScreen().render(HomeState(sessionLive = true, confirmSignOut = true, waitingTakes = 1)))
            .filterIsInstance<Label>().single { it.id == HomeNodeIds.CONFIRM_NOTE }.text
        assertEquals("home: one that waits, as for a live session", waiting, note(null, waiting = 1))
        assertEquals("home: none unowned beside one that waits", history, note(0, waiting = 1))
    }

    /** A failure means the question a tap opens does not carry the count the app gave. */
    @Test
    fun `the question a tap opens carries the count of the takes that go`() {
        facts = facts.copy(unownedTakes = 3)
        redraw()
        tap(HomeNodeIds.MENU)
        tap(HomeNodeIds.DRAWER_SIGN_OUT)
        val shownNote = nodesOf(page).filterIsInstance<Label>().single { it.id == HomeNodeIds.CONFIRM_NOTE }.text
        assertEquals("home: the note after the tap", history + threeDeleted, shownNote)
    }
}
