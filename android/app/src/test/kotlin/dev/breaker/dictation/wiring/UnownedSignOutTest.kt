package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the next person sees after a sign-out, through the real root. When the phone does not know whose data it holds,
 * the history stays with a mark beside the owner file, and the next sign-in clears everything, whoever signs in. When
 * it knows the owner, the data stays for that person.
 */
class UnownedSignOutTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { UnownedSignOutRig(tmp.root) }

    /** Signs out with no owner to name, then lets account [next] in; [seed] stores what the phone holds of the first person. */
    private fun assertTheNextSignInClears(next: Long, seed: () -> Unit) {
        seed()
        rig.seedData()
        rig.phone.signOut()
        assertFalse("app: something is stored", rig.phone.sync.accountStored())
        assertEquals("app: an owner is guessed", OwnerState.None, rig.ownerFile.read())
        assertEquals("app: the history goes with the sign-out", listOf("note-a", "note-b"), rig.rows)

        assertEquals("app: the next sign-in", SignInReturnState.TAKEN, rig.phone.signIn(next))
        rig.assertNothingLeft("after the next sign-in")
        assertFalse("app: the mark outlives the clear", rig.mark.exists())
        assertEquals("app: the owner after the sign-in", OwnerState.Known(next), rig.ownerFile.read())
        assertFalse("app: a clear is left for the next start", rig.markers.signInClearMarkerIsSet())
    }

    @Test
    fun `owner-less sign-out, then the next sign-in by another account sees no history, queue or training of the one before`() =
        assertTheNextSignInClears(9L) {
            rig.seedKeys()
            rig.seedRecord(null)
        }

    @Test
    fun `the same person finds nothing either, because nobody can tell`() =
        assertTheNextSignInClears(7L) {
            rig.seedKeys()
            rig.seedRecord(null)
        }

    @Test
    fun `a session file that does not open leaves nothing for the next account`() =
        assertTheNextSignInClears(9L) { rig.seedUnreadableRecord() }

    @Test
    fun `keys without a session leave nothing for the next account`() = assertTheNextSignInClears(9L) { rig.seedKeys() }

    @Test
    fun `the mark of an owner-less sign-out is an empty file`() {
        rig.seedRecord(null)
        rig.phone.signOut()
        assertTrue("app: the data of nobody has no mark", rig.mark.isFile)
        assertEquals("app: the mark says something about a person", 0L, rig.mark.length())
    }

    /** Signs out with an owner the phone knows, then lets the same person in. */
    private fun assertTheOwnerKeepsAll() {
        rig.seedData()
        rig.phone.signOut()
        assertFalse("app: a named owner leaves a mark", rig.mark.exists())
        assertEquals("app: the owner after the sign-out", OwnerState.Known(7L), rig.ownerFile.read())
        rig.assertAllThere("after the sign-out")
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L))
        rig.assertAllThere("after the sign-in of the same person")
        assertEquals("app: a clear ran", emptyList<String>(), rig.steps)
    }

    @Test
    fun `the normal known-owner sign-out unchanged, history stays`() {
        rig.seedKeys()
        rig.seedRecord(7L)
        rig.ownerFile.write(7L)
        assertTheOwnerKeepsAll()
    }

    @Test
    fun `a record that names its account keeps all with no owner on file`() {
        rig.seedRecord(7L)
        assertTheOwnerKeepsAll()
    }

    @Test
    fun `an owner on file keeps all beside a record that names no account`() {
        rig.seedRecord(null)
        rig.ownerFile.write(7L)
        rig.seedData()
        rig.phone.signOut()
        assertFalse("app: a named owner leaves a mark", rig.mark.exists())
        rig.assertAllThere("after the sign-out")
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L))
        rig.assertAllThere("after the sign-in of the same person")
    }

    @Test
    fun `an earlier mark is gone after a sign-in, and the sign-out after it keeps the data of that person`() {
        rig.seedRecord(null)
        rig.seedData()
        rig.phone.signOut()
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L))
        assertFalse("app: the mark outlives a sign-in", rig.mark.exists())
        rig.steps.clear()
        assertTheOwnerKeepsAll()
    }

    @Test
    fun `the first sign-in on a phone nobody signed in on keeps the history`() {
        rig.seedData()
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L))
        rig.assertAllThere("after the first sign-in")
        assertFalse("app: a mark with no sign-out", rig.mark.exists())
    }

    @Test
    fun `an owner that cannot be recorded leaves the mark`() {
        rig.seedRecord(7L)
        rig.seedData()
        rig.blockTheOwner()
        rig.phone.signOut()
        assertEquals("app: the control, no owner is recorded", OwnerState.None, rig.ownerFile.read())
        assertTrue("app: the data of a person who is not on file has no mark", rig.mark.isFile)
        rig.freeTheOwner()
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(9L))
        rig.assertNothingLeft("after the next sign-in")
    }

    /** A failure means that a person the phone knows loses the history the note said would stay. */
    @Test
    fun `a mark of a cut-off sign-out is gone once a later sign-out names the owner`() {
        rig.seedRecord(7L)
        rig.seedData()
        rig.blockTheOwner()
        rig.atLogout = { throw ProcessGone() }
        assertThrows(ProcessGone::class.java) { rig.phone.signOut() }
        assertTrue("app: the control, the cut-off sign-out left its mark", rig.mark.isFile)
        rig.restart()
        rig.freeTheOwner()
        rig.atLogout = { }
        rig.phone.signOut()
        assertEquals("app: the owner after the later sign-out", OwnerState.Known(7L), rig.ownerFile.read())
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L))
        rig.assertAllThere("after the sign-in of the same person")
        assertFalse("app: a mark stands beside a named owner", rig.mark.exists())
    }

    /** The start files the owner of a session without keys. That is no sign-out, so a failure leaves session and data as they are. */
    @Test
    fun `a start that cannot record the owner leaves no mark`() {
        rig.seedRecord(7L)
        rig.seedData()
        rig.blockTheOwner()
        rig.phone.startUp()
        assertTrue("app: the session goes although nobody is on file", authSessionFile(tmp.root).isFile)
        assertFalse("app: a start marks the data", rig.mark.exists())
        rig.assertAllThere("after the start")
    }

    /** No sign-out in between: the version bound compares the keys of one account, and 9 is another one. */
    @Test
    fun `another person signs in over a refused session at a lower key version and gets nothing of it`() {
        val waiting = WaitingTakesRig(tmp.root)
        val firstToken = "a".repeat(43)
        waiting.server.keyVersion = 3
        assertEquals(SignInReturnState.TAKEN, waiting.phone.signIn(7L, firstToken, 3))
        waiting.phone.settle()
        waiting.server.accounts.remove(firstToken)
        waiting.phone.take(1)
        waiting.phone.settle()
        assertEquals("app: the push answer", listOf(401), waiting.server.statuses)
        assertEquals("app: the take waits", 1, waiting.rows.size)

        waiting.server.keyVersion = 1
        assertEquals("app: the sign-in of another person", SignInReturnState.TAKEN, waiting.phone.signIn(9L, "b".repeat(43), 1))
        waiting.phone.settle()
        assertEquals("app: the take goes to another person", emptyList<StoredTake>(), waiting.server.stored)
        assertEquals("app: the take of the person before stays", 0, waiting.rows.size)
        assertEquals("app: the owner", OwnerState.Known(9L), waiting.ownerFile.read())
    }
}
