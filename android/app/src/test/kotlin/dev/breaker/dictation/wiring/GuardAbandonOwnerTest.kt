package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Who owns the queue after a failed sign-in. A sign-out leaves the queue on the phone under its owner, so a sign-in
 * that fails must leave that owner on file: otherwise the next person takes over the queue. Real owner and marker
 * files in a temporary folder.
 */
class GuardAbandonOwnerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val queue: MutableList<String> = arrayListOf("take-a")
    private var queueError: RuntimeException? = null
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }
    private val guard by lazy {
        LocalAccountChangeGuard(
            ownerFile = ownerFile,
            markerFile = ClearMarkers(tmp.root).signInMarkerFile,
            clearQueue = {
                queueError?.let { throw it }
                queue.clear()
            },
            clearCursor = { },
            clearRows = { },
            clearTombstones = { },
            clearTraining = { },
        )
    }

    private fun failedClear(newAccountId: Long) {
        queueError = IllegalStateException("the queue cannot be cleared")
        try {
            guard.beforeStore(newAccountId, PreviousIdentity.None)
            fail("app: a failed queue clear did not refuse the sign-in")
        } catch (expected: IllegalStateException) {
            guard.abandon()
        }
        queueError = null
    }

    @Test
    fun `after a sign-out a failed sign-in of the same person keeps the owner and the next person clears the queue`() {
        ownerFile.write(1L)
        guard.beforeStore(1L, PreviousIdentity.None)
        guard.abandon()
        assertEquals("app: the owner of the kept queue is gone", OwnerState.Known(1L), ownerFile.read())
        assertEquals("app: the queue of the same person is emptied", listOf("take-a"), queue)
        guard.beforeStore(2L, PreviousIdentity.None)
        assertTrue("app: another person takes over the queue", queue.isEmpty())
    }

    @Test
    fun `a failed sign-in whose queue clear throws keeps the owner and the next person clears the queue`() {
        ownerFile.write(1L)
        failedClear(2L)
        assertEquals("app: the owner of the uncleared queue is gone", OwnerState.Known(1L), ownerFile.read())
        guard.beforeStore(3L, PreviousIdentity.None)
        assertTrue("app: another person takes over the queue", queue.isEmpty())
    }

    @Test
    fun `an unreadable owner stays unreadable when the queue clear throws`() {
        File(tmp.root, LocalOwnerFile.FILE_NAME).writeText("not-an-id")
        failedClear(2L)
        assertEquals("app: the unreadable owner is gone", OwnerState.Unknown, ownerFile.read())
    }

    @Test
    fun `a failed sign-in of another person after the clear leaves no owner`() {
        ownerFile.write(1L)
        guard.beforeStore(2L, PreviousIdentity.None)
        guard.abandon()
        assertTrue("app: the queue of the owner on file is kept", queue.isEmpty())
        assertEquals("app: an owner is on file for an empty phone", OwnerState.None, ownerFile.read())
    }

    @Test
    fun `a second guarded store in one attempt keeps the facts of the first`() {
        ownerFile.write(1L)
        guard.beforeStore(2L, PreviousIdentity.None)
        guard.beforeStore(2L, PreviousIdentity.None)
        guard.abandon()
        assertEquals("app: the failed account stays on file", OwnerState.None, ownerFile.read())
    }

    @Test
    fun `a failed first sign-in leaves the phone without an owner`() {
        guard.beforeStore(1L, PreviousIdentity.None)
        guard.abandon()
        assertEquals("app: a failed first sign-in left an owner", OwnerState.None, ownerFile.read())
    }

    @Test
    fun `a failed sign-in over a live session without an owner file records the live session`() {
        guard.beforeStore(2L, PreviousIdentity.Known(2L))
        guard.abandon()
        assertEquals("app: the owner after the failed sign-in", OwnerState.Known(2L), ownerFile.read())
    }
}
