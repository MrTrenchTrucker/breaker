package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The mark of a sign-out without an owner when something goes wrong: the process ends, a clear fails, a sign-in fails or
 * the mark cannot be written. A failure of any of these means that the next person can see the data of the one before.
 *
 * The session file does not open in most of these tests. Such a record names nobody and reads as no session, so only
 * the mark tells the next sign-in to clear.
 */
class UnownedMarkTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { UnownedSignOutRig(tmp.root) }

    private val everyStep = listOf("kept", "queue", "cursor", "rows", "tombstones", "training")

    private fun seedUnreadable() {
        rig.seedUnreadableRecord()
        rig.seedData()
    }

    private fun assertTheNextSignInClears(account: Long) {
        assertEquals("app: the next sign-in", SignInReturnState.TAKEN, rig.phone.signIn(account))
        rig.assertNothingLeft("after the next sign-in")
        assertFalse("app: the mark outlives the clear", rig.mark.isFile)
        assertFalse("app: a clear is left for the next start", rig.markers.signInClearMarkerIsSet())
        assertEquals("app: the owner", OwnerState.Known(account), rig.ownerFile.read())
    }

    @Test
    fun `the mark is there before the record goes`() {
        seedUnreadable()
        val seen = mutableListOf<Boolean>()
        rig.atLogout = { seen += listOf(rig.mark.isFile, authSessionFile(tmp.root).isFile) }
        rig.phone.signOut()
        assertEquals("app: at the logout, the mark and the record", listOf(true, true), seen)
        assertFalse("app: the control, the logout ran", authSessionFile(tmp.root).exists())
    }

    @Test
    fun `the same with a kill after the mark and before the record removal`() {
        seedUnreadable()
        rig.atLogout = { throw ProcessGone() }
        assertThrows(ProcessGone::class.java) { rig.phone.signOut() }
        rig.restart()
        assertTrue("app: the record is gone", authSessionFile(tmp.root).isFile)
        assertTrue("app: the kill took the mark", rig.mark.isFile)
        rig.phone.startUp()
        assertTrue("app: the start took the mark", rig.mark.isFile)
        assertTheNextSignInClears(9L)
    }

    @Test
    fun `the start-up finish of a killed sign-out keeps the mark`() {
        seedUnreadable()
        rig.afterSignOutMarker = { throw ProcessGone() }
        assertThrows(ProcessGone::class.java) { rig.phone.signOut() }
        assertTrue("app: the control, the sign-out is unfinished", rig.markers.signOutClearMarkerIsSet())
        rig.restart()
        rig.phone.startUp()
        assertFalse("app: the finish did not run", rig.markers.signOutClearMarkerIsSet())
        assertEquals("app: takes of nobody are kept", emptyList<String>(), rig.takes)
        assertEquals("app: the finish of a sign-out clears the history", listOf("note-a", "note-b"), rig.rows)
        assertTrue("app: the finish took the mark", rig.mark.isFile)
        assertTheNextSignInClears(9L)
    }

    @Test
    fun `a clear that throws keeps the mark and the next sign-in clears again`() {
        seedUnreadable()
        rig.phone.signOut()
        rig.queueFailure = IllegalStateException("the queue cannot be cleared")
        assertEquals("app: a failed clear lets a person in", SignInReturnState.NOT_FINISHED, rig.phone.signIn(9L))
        assertTrue("app: the mark goes before the clear is done", rig.mark.isFile)
        assertEquals("app: the control, the history is there", 2, rig.rows.size)
        rig.queueFailure = null
        assertTheNextSignInClears(8L)
    }

    @Test
    fun `a sign-in that fails after its clear keeps the mark and the next one clears again`() {
        seedUnreadable()
        rig.phone.signOut()
        rig.steps.clear()
        rig.blockTheSignIn()
        assertEquals("app: the sign-in stored its keys", SignInReturnState.NOT_FINISHED, rig.phone.signIn(9L))
        assertEquals("app: the control, the clear ran to its end", everyStep, rig.steps)
        assertTrue("app: a failed sign-in takes the mark", rig.mark.isFile)
        rig.freeTheSignIn()
        rig.seedData()
        assertTheNextSignInClears(8L)
    }

    @Test
    fun `the start-up finish of a killed sign-in takes the mark with the data`() {
        seedUnreadable()
        rig.phone.signOut()
        rig.markers.setSignInClearMarker()
        rig.restart()
        rig.phone.startUp()
        rig.assertNothingLeft("after the start")
        assertFalse("app: the mark outlives the clear of the start", rig.mark.exists())
        rig.seedData()
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(9L))
        rig.assertAllThere("after the first sign-in on the empty phone")
    }

    @Test
    fun `mark write failing, cleared at sign-out`() {
        seedUnreadable()
        rig.blockTheMark()
        val dataAtLogout = mutableListOf<Int>()
        rig.atLogout = { dataAtLogout += rig.rows.size + rig.takes.size }
        rig.phone.signOut()
        assertEquals("app: the record goes before the data", listOf(0), dataAtLogout)
        rig.assertNothingLeft("after the sign-out")
        assertFalse("app: a clear is left for the next start", rig.markers.signInClearMarkerIsSet())
        assertFalse("app: the record stays", authSessionFile(tmp.root).exists())
        assertEquals("app: the next sign-in", SignInReturnState.TAKEN, rig.phone.signIn(9L))
        rig.assertNothingLeft("for another account")
    }

    /** The clear of the sign-out and the clear of an account change must never drift apart. */
    @Test
    fun `the clear at the sign-out runs the steps of an account change in their order`() {
        seedUnreadable()
        rig.blockTheMark()
        rig.phone.signOut()
        assertEquals("app: the steps of the sign-out, then its own queue step", everyStep + "queue", rig.steps)
        rig.steps.clear()
        rig.ownerFile.write(7L)
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(9L))
        assertEquals("app: the steps of an account change", everyStep, rig.steps)
    }

    @Test
    fun `a kill in the clear at the sign-out is finished by the next start`() {
        seedUnreadable()
        rig.blockTheMark()
        rig.queueFailure = ProcessGone()
        assertThrows(ProcessGone::class.java) { rig.phone.signOut() }
        rig.queueFailure = null
        assertEquals("app: the control, the history is there", 2, rig.rows.size)
        rig.restart()
        rig.phone.startUp()
        rig.assertNothingLeft("after the start")
        assertFalse("app: the finish did not run", rig.markers.signInClearMarkerIsSet())
    }

    @Test
    fun `a clear that fails at the sign-out is owed by the next sign-in until one clears`() {
        seedUnreadable()
        rig.blockTheMark()
        rig.queueFailure = IllegalStateException("the queue cannot be cleared")
        rig.phone.signOut()
        assertFalse("app: the control, the record is gone", authSessionFile(tmp.root).exists())
        assertTrue("app: nothing tells that a clear is owed", rig.markers.signInClearMarkerIsSet())
        assertEquals("app: a failed clear lets a person in", SignInReturnState.NOT_FINISHED, rig.phone.signIn(9L))
        assertTrue("app: a failed sign-in takes the marker", rig.markers.signInClearMarkerIsSet())
        rig.queueFailure = null
        assertTheNextSignInClears(8L)
    }

    /** The queue is a database and needs room to clear; the history and the recordings must not wait for it. */
    @Test
    fun `with no mark and no marker a failed queue clear does not keep the history and the training`() {
        seedUnreadable()
        rig.blockTheMark()
        rig.blockTheMarker()
        rig.queueFailure = IllegalStateException("the queue cannot be cleared")
        rig.phone.signOut()
        rig.assertHistoryAndRecordingsGone("after the sign-out")
        assertEquals("app: the control, the queue clear failed", 1, rig.takes.size)
    }

    @Test
    fun `a mark that can be written only after the logout tells the next sign-in to clear`() {
        seedUnreadable()
        rig.blockTheMark()
        rig.blockTheMarker()
        rig.queueFailure = IllegalStateException("the queue cannot be cleared")
        rig.atLogout = {
            rig.freeTheMark()
            rig.freeTheMarker()
        }
        rig.phone.signOut()
        assertEquals("app: the control, the queue clear failed", 1, rig.takes.size)
        rig.queueFailure = null
        assertTheNextSignInClears(9L)
    }

    @Test
    fun `with no marker the sign-out clears all the same and leaves no mark behind`() {
        seedUnreadable()
        rig.blockTheMark()
        rig.blockTheMarker()
        rig.atLogout = {
            rig.freeTheMark()
            rig.freeTheMarker()
        }
        rig.phone.signOut()
        rig.assertNothingLeft("after the sign-out")
        assertFalse("app: a mark stands over an empty phone", rig.mark.exists())
    }
}
