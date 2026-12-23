package dev.breaker.dictation.ui.screen.home

import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Home says about takes that are not on the server: the note under the sign-out question, and the
 * line about takes the server refused. The sentences are written out here, so a changed word is seen.
 */
class HomeWaitingTakesTest {

    private val screen = HomeScreen()

    private val history = "Your history stays on this phone."
    private val oneWaits = " 1 dictation is not on the server. It stays on this phone and is sent when you sign in again. " +
        "If another person signs in on this phone, it is deleted."
    private val threeWait = " 3 dictations are not on the server. They stay on this phone and are sent when you sign in again. " +
        "If another person signs in on this phone, they are deleted."
    private val recording = " The recording that waits for another try is deleted."
    private val oneRefused = "1 dictation could not be sent because the account's password was changed or reset."
    private val threeRefused = "3 dictations could not be sent because the account's password was changed or reset."

    /** The text of the label [id] on the page drawn for [state], or null when it is not drawn. */
    private fun textOf(state: HomeState, id: String): String? =
        screen.render(state).nodes.flatMap { it.flatten() }.filterIsInstance<Label>().firstOrNull { it.id == id }?.text

    private fun note(waiting: Int, kept: Boolean = false): String? =
        textOf(HomeState(confirmSignOut = true, waitingTakes = waiting, recordingKept = kept), HomeNodeIds.CONFIRM_NOTE)

    private fun refused(count: Int, live: Boolean): String? =
        textOf(HomeState(refusedTakes = count, sessionLive = live), HomeNodeIds.REFUSED)

    private fun waiting(count: Int, live: Boolean = false, refused: Int = 0): String? =
        textOf(HomeState(waitingTakes = count, refusedTakes = refused, sessionLive = live), HomeNodeIds.WAITING)

    /** A failure means the note warns about takes when none waits. */
    @Test
    fun `the note is the history sentence alone when no take waits`() {
        assertEquals("home: the note at zero", history, note(0))
        assertEquals("home: a negative count is none", history, note(-2))
    }

    /** A failure means the note does not say what happens to the takes that wait. */
    @Test
    fun `the note names the takes that wait and what happens to them`() {
        assertEquals("home: the note for one take", history + oneWaits, note(1))
        assertEquals("home: the note for three takes", history + threeWait, note(3))
    }

    /** A failure means the note is silent about the recording a sign-out deletes, or puts it in the wrong place. */
    @Test
    fun `the note ends with the recording that is deleted`() {
        assertEquals("home: a recording and no take", history + recording, note(0, kept = true))
        assertEquals("home: a recording and one take", history + oneWaits + recording, note(1, kept = true))
        assertEquals("home: a recording and three takes", history + threeWait + recording, note(3, kept = true))
    }

    /** A failure means a refused take is silent, or a live session is told the wrong way to send it. */
    @Test
    fun `the refused line tells a live session to sign out and in again`() {
        assertEquals("home: one refused, live", "$oneRefused Sign out, then sign in again, to send it.", refused(1, live = true))
        assertEquals("home: three refused, live", "$threeRefused Sign out, then sign in again, to send them.", refused(3, live = true))
    }

    /** A failure means a phone whose session has ended is silent about its takes, or names no way to send them. */
    @Test
    fun `a session that is not live names the takes that wait and the place to sign in`() {
        assertEquals("home: one waits", "1 dictation waits on this phone. Sign in under Settings to send it.", waiting(1))
        assertEquals("home: three wait", "3 dictations wait on this phone. Sign in under Settings to send them.", waiting(3))
    }

    /** A failure means the line about waiting takes is drawn when it has nothing to say, or beside a live session. */
    @Test
    fun `no waiting line is drawn at zero or while the session is live`() {
        assertNull("home: none waits", waiting(0))
        assertNull("home: a negative count is none", waiting(-1))
        assertNull("home: a live session sends them itself", waiting(3, live = true))
    }

    /** A failure means a refused take gets two lines without a live session, or is told to sign out first. */
    @Test
    fun `a refused take is told by the waiting line alone when the session is not live`() {
        assertEquals("home: the waiting line", "1 dictation waits on this phone. Sign in under Settings to send it.", waiting(1, refused = 1))
        assertNull("home: no second line", textOf(HomeState(waitingTakes = 1, refusedTakes = 1, sessionLive = false), HomeNodeIds.REFUSED))
        assertNull("home: no refused line without a count that waits", refused(1, live = false))
    }

    /** A failure means the waiting line is not in the place of the refused line, or is a control. */
    @Test
    fun `the waiting line stands between the transcript and the notice as text`() {
        val nodes = screen.render(HomeState(waitingTakes = 1, sessionLive = false, notice = "n")).nodes
        val order = nodes.map { it.id }
        val at = order.indexOf(HomeNodeIds.WAITING)
        assertEquals("home: the line follows the transcript", order.indexOf(HomeNodeIds.TRANSCRIPT) + 1, at)
        assertEquals("home: the notice follows the line", at + 1, order.indexOf(HomeNodeIds.NOTICE))
        val label = nodes[at] as Label
        assertEquals("home: the line's slot", PaletteSlot.TEXT, label.color)
        assertEquals("home: the line's role", TypeRole.BODY, label.role)
    }

    /** A failure means the refused line is drawn with nothing to say. */
    @Test
    fun `no refused line is drawn when no take is refused`() {
        for (live in listOf(true, false)) {
            assertNull("home: none refused, live $live", refused(0, live))
            assertNull("home: a negative count is none, live $live", refused(-1, live))
        }
        assertNull("home: a take that waits is not a refused one", textOf(HomeState(waitingTakes = 3), HomeNodeIds.REFUSED))
    }

    /** A failure means the refused line is not a page line of its own beside the notice. */
    @Test
    fun `the refused line stands between the transcript and the notice in the text slot`() {
        val nodes = screen.render(HomeState(refusedTakes = 1, notice = "n", line = "l")).nodes
        val order = nodes.map { it.id }
        val at = order.indexOf(HomeNodeIds.REFUSED)
        assertEquals("home: the line follows the transcript", order.indexOf(HomeNodeIds.TRANSCRIPT) + 1, at)
        assertEquals("home: the notice follows the line", at + 1, order.indexOf(HomeNodeIds.NOTICE))
        val label = nodes[at] as Label
        assertEquals("home: the line's slot", PaletteSlot.TEXT, label.color)
        assertEquals("home: the line's role", TypeRole.BODY, label.role)
    }

    /** A failure means the handler's own redraw after the ask loses the counts the host pushed. */
    @Test
    fun `the question a tap opens carries the counts the host gave`() {
        val handler = HomeIntentHandler(screen)
        handler.show(HomeState(menuOpen = true, waitingTakes = 1, recordingKept = true))
        val asked = handler.tap(HomeNodeIds.DRAWER_SIGN_OUT)
        val shown = asked.nodes.flatMap { it.flatten() }.filterIsInstance<Label>().filter { it.id == HomeNodeIds.CONFIRM_NOTE }
        assertTrue("home: one note is drawn", shown.size == 1)
        assertEquals("home: the note after the tap", history + oneWaits + recording, shown[0].text)
    }
}
