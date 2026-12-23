package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The queue step of a sign-out: the queue stays while an owner is on file and goes when nobody is named. The owner
 * file and the markers are real files in a temporary folder; the stores are recorded fakes. Not tried on a phone.
 */
class SignOutQueueTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val steps: MutableList<String> = ArrayList()
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }
    private val markers by lazy { ClearMarkers(tmp.root) }

    private fun queueStep(identity: PreviousIdentity): SignOutQueue =
        signOutQueue(tmp.root, { identity }) { steps.add("queue") }

    private fun startUpFinish(identity: PreviousIdentity): Boolean = finishStartUpClears(
        markers = markers,
        filesDir = tmp.root,
        previousIdentity = { identity },
        clearQueue = { steps.add("queue") },
        clearCursor = { steps.add("cursor") },
        clearRows = { steps.add("rows") },
        clearTombstones = { steps.add("tombstones") },
        clearTraining = { steps.add("training") },
        clearInstalledModel = { steps.add("model") },
    )

    @Test
    fun `a known session with no owner on file records the owner and the queue stays`() {
        val queue = queueStep(PreviousIdentity.Known(7L))
        queue.recordOwner()
        queue.clearWhenUnowned()
        assertEquals("app: the owner of the queue", OwnerState.Known(7L), ownerFile.read())
        assertEquals("app: the queue of a named owner is emptied", emptyList<String>(), steps)
    }

    @Test
    fun `a record without an account id names nobody and the queue is cleared`() {
        val queue = queueStep(PreviousIdentity.Unknown)
        queue.recordOwner()
        queue.clearWhenUnowned()
        assertEquals("app: an owner is guessed", OwnerState.None, ownerFile.read())
        assertEquals("app: a queue without an owner is kept", listOf("queue"), steps)
    }

    @Test
    fun `an owner on file stays when the stored record names nobody`() {
        ownerFile.write(7L)
        val queue = queueStep(PreviousIdentity.None)
        queue.recordOwner()
        queue.clearWhenUnowned()
        assertEquals("app: the owner on file changed", OwnerState.Known(7L), ownerFile.read())
        assertEquals("app: the queue of a named owner is emptied", emptyList<String>(), steps)
    }

    @Test
    fun `an owner on file that differs from the live session gives way to the session`() {
        ownerFile.write(2L)
        queueStep(PreviousIdentity.Known(1L)).recordOwner()
        assertEquals("app: the queue is filed under another account", OwnerState.Known(1L), ownerFile.read())
    }

    @Test
    fun `an owner file that cannot be read gives way to a session that names its account`() {
        File(tmp.root, LocalOwnerFile.FILE_NAME).writeText("not-an-id")
        val queue = queueStep(PreviousIdentity.Known(7L))
        queue.recordOwner()
        queue.clearWhenUnowned()
        assertEquals("app: the owner of the queue", OwnerState.Known(7L), ownerFile.read())
        assertEquals("app: the queue step ran", emptyList<String>(), steps)
    }

    @Test
    fun `an owner file that cannot be read stays when the session names nobody so the next sign-in clears`() {
        File(tmp.root, LocalOwnerFile.FILE_NAME).writeText("not-an-id")
        for (identity in listOf(PreviousIdentity.None, PreviousIdentity.Unknown)) {
            val queue = queueStep(identity)
            queue.recordOwner()
            queue.clearWhenUnowned()
            assertEquals("app: an owner is guessed for $identity", OwnerState.Unknown, ownerFile.read())
        }
        assertEquals("app: the queue step ran", emptyList<String>(), steps)
    }

    @Test
    fun `an owner is on file once one is recorded and none on a phone nobody signed in on`() {
        assertFalse("app: an owner on a new phone", queueStep(PreviousIdentity.None).ownerOnFile())
        ownerFile.write(7L)
        assertTrue("app: the recorded owner is not seen", queueStep(PreviousIdentity.None).ownerOnFile())
    }

    @Test
    fun `the start-up finish of a sign-out keeps the queue of a named owner and clears the rest`() {
        ownerFile.write(7L)
        markers.setSignOutClearMarker()
        assertTrue("app: the finish did not run", startUpFinish(PreviousIdentity.None))
        assertEquals("app: the steps of the finish", listOf("tombstones", "cursor", "model"), steps)
        assertFalse("app: the marker stays set", markers.signOutClearMarkerIsSet())
    }

    private val nameplate by lazy { File(tmp.root, QueueNameplate.FILE_NAME) }

    @Test
    fun `the name on the queue goes with an unowned queue and stays with a queue that is kept`() {
        nameplate.writeText("7\nada")
        ownerFile.write(7L)
        queueStep(PreviousIdentity.None).clearWhenUnowned()
        assertTrue("app: a kept queue lost its name", nameplate.exists())
        ownerFile.clear()
        queueStep(PreviousIdentity.None).clearWhenUnowned()
        assertFalse("app: an empty queue keeps the name of the last person", nameplate.exists())
    }

    @Test
    fun `a clear that fails leaves the name on the rows`() {
        nameplate.writeText("7\nada")
        val step = signOutQueue(tmp.root, { PreviousIdentity.None }) { throw IllegalStateException("the queue cannot be cleared") }
        try {
            step.clearWhenUnowned()
        } catch (expected: IllegalStateException) {
            steps.add("refused")
        }
        assertEquals("app: the failed clear is hidden", listOf("refused"), steps)
        assertTrue("app: rows of a named person lost their name", nameplate.exists())
    }

    @Test
    fun `the start-up finish of a sign-in takes the name away with the queue`() {
        nameplate.writeText("7\nada")
        markers.setSignInClearMarker()
        assertTrue("app: the finish did not run", startUpFinish(PreviousIdentity.Known(7L)))
        assertFalse("app: an empty queue keeps the name of the last person", nameplate.exists())
    }

    @Test
    fun `the start-up finish of a sign-out takes the name away with an unowned queue only`() {
        nameplate.writeText("7\nada")
        ownerFile.write(7L)
        markers.setSignOutClearMarker()
        startUpFinish(PreviousIdentity.None)
        assertTrue("app: a kept queue lost its name", nameplate.exists())
        ownerFile.clear()
        markers.setSignOutClearMarker()
        startUpFinish(PreviousIdentity.None)
        assertFalse("app: an empty queue keeps the name of the last person", nameplate.exists())
    }

    @Test
    fun `the start-up finish of a sign-in clears the queue even when an owner is on file`() {
        ownerFile.write(7L)
        markers.setSignInClearMarker()
        assertTrue("app: the finish did not run", startUpFinish(PreviousIdentity.Known(7L)))
        assertEquals("app: the steps of the finish", listOf("queue", "cursor", "rows", "tombstones", "training"), steps)
    }
}
