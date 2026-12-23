package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A process that ends in the middle of an account change can leave the keys of one person beside the session of
 * another. The start-up finish then ends the session and the keys on the phone, so the person signs in again and no
 * take is sealed with keys the account does not know. A session with no keys beside it ends at the start as well, and
 * its takes wait for the sign-in. Real files in a temporary folder. Not tried on a phone.
 */
class StartUpEndsSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { WaitingTakesRig(tmp.root) }
    private val markers by lazy { ClearMarkers(tmp.root) }
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }
    private val steps: MutableList<String> = mutableListOf()

    /** The start-up finish over noted steps. */
    private fun finish(
        identity: () -> PreviousIdentity = { PreviousIdentity.Known(7L) },
        endSession: () -> Unit = { steps += "session" },
        endSessionWithoutKeys: () -> Unit = { },
    ): Boolean = finishStartUpClears(
        markers = markers,
        filesDir = tmp.root,
        previousIdentity = identity,
        clearQueue = { steps += "queue" },
        clearCursor = { steps += "cursor" },
        clearRows = { steps += "rows" },
        clearTombstones = { steps += "tombstones" },
        clearTraining = { steps += "training" },
        clearInstalledModel = { steps += "model" },
        endSession = endSession,
        endSessionWithoutKeys = endSessionWithoutKeys,
    )

    /** Account 7 is signed in; the process ends after a sign-in of another person stored its keys and before its session. */
    private fun startAfterForeignKeys(): WaitingTakesRig.Phone {
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L, "a".repeat(43), 1))
        rig.phone.settle()
        rig.phone.markers.setSignInClearMarker()
        rig.phone.root.credentialVault.saveKeys(AccountKeys(DataEncryptionKey(hrDekBytes()), BoxPrivateKey(hrBoxBytes())), 2)
        rig.restart()
        assertTrue("app: the phone looks signed in at the start", rig.phone.root.sessionLive.liveNow())
        return rig.phone
    }

    /** The finish with the session step the application class names. */
    private fun WaitingTakesRig.Phone.finishStart(): Boolean = finishStartUpClears(
        markers = markers,
        filesDir = tmp.root,
        previousIdentity = root.previousIdentity,
        clearQueue = { rig.rows.clear() },
        clearCursor = { },
        clearRows = { },
        clearTombstones = { },
        clearTraining = { },
        clearInstalledModel = { },
        endSession = { sync.endOnThisPhone() },
        endSessionWithoutKeys = { sync.endWithoutKeys() },
    )

    @Test
    fun `the session ends after the owner is written and before the marker goes`() {
        markers.setSignInClearMarker()
        var ownerAtEnd: OwnerState? = null
        var markerAtEnd = false
        val finished = finish(endSession = {
            steps += "session"
            ownerAtEnd = ownerFile.read()
            markerAtEnd = markers.signInClearMarkerIsSet()
        })
        assertTrue("app: the backfill must be skipped", finished)
        assertEquals(listOf("queue", "cursor", "rows", "tombstones", "training", "session"), steps)
        assertEquals("app: the owner is read from a session that is gone", OwnerState.Known(7L), ownerAtEnd)
        assertTrue("app: the marker goes before the session ended", markerAtEnd)
        assertFalse("app: the marker stays set", markers.signInClearMarkerIsSet())
    }

    @Test
    fun `a session that cannot be ended leaves the marker set and the next start tries again`() {
        markers.setSignInClearMarker()
        assertTrue("app: the backfill must be skipped", finish(endSession = { throw IllegalStateException("no") }))
        assertTrue("app: the marker is gone after a failed step", markers.signInClearMarkerIsSet())
        assertTrue(finish())
        assertEquals("app: the next start must end the session", 1, steps.count { it == "session" })
        assertFalse(markers.signInClearMarkerIsSet())
    }

    @Test
    fun `a start without a marker and an interrupted sign-out leave the session alone`() {
        assertFalse(finish())
        markers.setSignOutClearMarker()
        assertTrue(finish())
        assertFalse("app: a session ends that no sign-in interrupted", "session" in steps)
    }

    @Test
    fun `the keys of another person and the session go and the takes wait for the sign-in`() {
        val phone = startAfterForeignKeys()
        assertTrue(phone.finishStart())
        assertNull("app: the keys of another person stay", phone.root.credentialVault.readKeys())
        assertNull("app: the session stays beside no keys", phone.root.addressedSession())
        assertTrue("app: the flag changes off the main thread", phone.root.sessionLive.liveNow())
        phone.settle()
        assertFalse("app: the phone keeps looking signed in", phone.root.sessionLive.liveNow())
        assertTrue("app: Home is not drawn again", phone.redraws > 0)
        assertFalse("app: the marker stays set", phone.markers.signInClearMarkerIsSet())

        val id = phone.take(1)
        phone.settle()
        assertEquals("app: a take is sent with no session", emptyList<Int>(), rig.server.statuses)
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, "b".repeat(43), 1))
        phone.settle()
        assertEquals("app: the take after the sign-in", listOf(StoredTake(id, 1, 7L)), rig.server.stored)
    }

    @Test
    fun `the guard marks the change to another account so a kill before its session is healed`() {
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L, "a".repeat(43), 1))
        rig.phone.settle()
        val guard = localAccountChangeGuard(tmp.root, rig.phone.markers, { rig.rows.clear() }, { }, { }, { }, { })
        guard.beforeStore(9L, rig.phone.root.previousIdentity())
        rig.phone.root.credentialVault.saveKeys(AccountKeys(DataEncryptionKey(hrDekBytes()), BoxPrivateKey(hrBoxBytes())), 2)
        // The process ends here: the keys of account 9 stand beside the session of account 7.
        rig.restart()
        assertTrue("app: the start must find the change", rig.phone.markers.signInClearMarkerIsSet())
        assertTrue(rig.phone.finishStart())
        assertNull("app: the keys of account 9 stay", rig.phone.root.credentialVault.readKeys())
        assertNull("app: the session of account 7 stays", rig.phone.root.addressedSession())
        assertFalse("app: the marker stays set", rig.phone.markers.signInClearMarkerIsSet())
    }

    @Test
    fun `a sign-in that ends before the main thread hears of it keeps its live flag`() {
        val phone = startAfterForeignKeys()
        assertTrue(phone.finishStart())
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, "b".repeat(43), 1))
        phone.settle()
        assertNotNull(phone.root.addressedSession())
        assertTrue("app: the end of one session hides the sign-in after it", phone.root.sessionLive.liveNow())
    }

    @Test
    fun `keys that cannot be removed keep the marker and the session ends all the same`() {
        val phone = startAfterForeignKeys()
        // A folder with a file in it stands where the keys file is, so the delete is refused.
        val keys = credentialsFile(tmp.root)
        assertTrue(keys.delete())
        assertTrue(File(keys, "kept").mkdirs())
        assertTrue("app: the backfill must be skipped", phone.finishStart())
        phone.settle()
        assertTrue("app: the marker is gone although the keys stay", phone.markers.signInClearMarkerIsSet())
        assertNull(phone.root.addressedSession())
        assertFalse("app: the phone keeps looking signed in", phone.root.sessionLive.liveNow())
    }

    /** Account 7 is signed in; the process ends after the keys are removed and before anything takes their place. */
    private fun startWithoutKeys(): WaitingTakesRig.Phone {
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L, "a".repeat(43), 1))
        rig.phone.settle()
        rig.phone.root.credentialVault.wipeAll()
        rig.restart()
        assertTrue("app: the phone looks signed in at the start", rig.phone.root.sessionLive.liveNow())
        return rig.phone
    }

    @Test
    fun `a session without keys ends at the start and its take goes out after the sign-in`() {
        val phone = startWithoutKeys()
        val id = phone.take(1)
        phone.settle()
        assertEquals("app: a take without keys makes no request", emptyList<Int>(), rig.server.statuses)
        assertTrue("app: only the start can end the session", phone.root.sessionLive.liveNow())

        assertFalse("app: no store is cleared, so the backfill must run", phone.finishStart())
        phone.settle()
        assertNull("app: the session stays without keys", phone.root.addressedSession())
        assertFalse("app: the phone keeps looking signed in", phone.root.sessionLive.liveNow())
        assertTrue("app: Home is not drawn again", phone.redraws > 0)
        assertEquals("app: Home must name the take", 1, phone.sync.waitingTakes())

        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, "b".repeat(43), 1))
        phone.settle()
        assertEquals("app: the take after the sign-in", listOf(StoredTake(id, 1, 7L)), rig.server.stored)
    }

    @Test
    fun `the account of a session without keys is on file before the session ends`() {
        val phone = startWithoutKeys()
        phone.take(1)
        phone.settle()
        ownerFile.clear()
        assertFalse(phone.finishStart())
        assertNull(phone.root.addressedSession())
        assertEquals("app: nobody can tell whose takes wait", OwnerState.Known(7L), ownerFile.read())

        assertEquals(SignInReturnState.TAKEN, phone.signIn(9L, "c".repeat(43), 1))
        phone.settle()
        assertEquals("app: a take of one person is sent for another", emptyList<StoredTake>(), rig.server.stored)
    }

    @Test
    fun `a session with its keys stays at the start`() {
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L, "a".repeat(43), 1))
        rig.phone.settle()
        rig.restart()
        assertFalse(rig.phone.finishStart())
        rig.phone.settle()
        assertNotNull("app: a whole sign-in ends at the start", rig.phone.root.addressedSession())
        assertNotNull(rig.phone.root.credentialVault.readKeys())
        assertTrue(rig.phone.root.sessionLive.liveNow())
    }

    @Test
    fun `a session record that names no account stays`() {
        val key = SecretKeySpec(ByteArray(32) { 3 }, "AES")
        sessionVaultWiring(tmp.root, { key }, rig.phone.root.credentialVault).save("{}")
        assertEquals(PreviousIdentity.Unknown, rig.phone.root.previousIdentity())
        assertFalse(rig.phone.finishStart())
        assertTrue("app: the record goes and the next person gets the takes", authSessionFile(tmp.root).exists())
    }

    @Test
    fun `the step for a session without keys waits for the sign-in finish and never stops the start`() {
        markers.setSignInClearMarker()
        assertTrue(finish(endSession = { throw IllegalStateException("no") }, endSessionWithoutKeys = { steps += "no keys" }))
        assertFalse("app: the step runs while the marker stands", "no keys" in steps)
        markers.clearSignInClearMarker()
        assertFalse(finish(endSessionWithoutKeys = { steps += "no keys" }))
        assertEquals("app: the step must run", listOf("no keys"), steps.filter { it == "no keys" })
        assertFalse("app: a failed step stops the start", finish(endSessionWithoutKeys = { throw IllegalStateException("no") }))
    }
}
