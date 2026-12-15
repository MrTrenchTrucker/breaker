package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The start-up finishes: the interrupted sign-in clear first, then the interrupted sign-out clear,
 * as the real functions with fakes for the stores and a real owner and marker file in a temporary
 * directory. These are the W tests of the sign-in clear: W1 rows gone and the backfill skipped, W2
 * the owner from the known stored session, W3 idempotent, plus the unknown and the unreadable
 * stored sessions and the crash between the history clear and the owner write. The owner is never
 * logged and never in a message, so nothing here checks a message.
 */
class FinishStartUpClearsTest {
    private lateinit var dir: File
    private lateinit var markers: ClearMarkers
    private lateinit var ownerFile: LocalOwnerFile
    private val rows = mutableListOf<String>("a-note", "b-note")
    private var queueCleared = false
    private var cursorCleared = false
    private var tombstonesCleared = false
    private var identity: () -> PreviousIdentity = { PreviousIdentity.None }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("startup-clears").toFile()
        markers = ClearMarkers(dir)
        ownerFile = LocalOwnerFile(File(dir, LocalOwnerFile.FILE_NAME))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun finishes(): Boolean = finishStartUpClears(
        markers = markers,
        filesDir = dir,
        previousIdentity = identity,
        clearQueue = { queueCleared = true },
        clearCursor = { cursorCleared = true },
        clearRows = { rows.clear() },
        clearTombstones = { tombstonesCleared = true },
        clearTraining = { },
        clearInstalledModel = { },
    )

    @Test
    fun `W1 a set marker with rows present ends with the rows gone the backfill skipped and the marker cleared`() {
        markers.setSignInClearMarker()
        identity = { PreviousIdentity.Known(2L) }
        assertTrue("the finish must report the clear so the backfill is skipped", finishes())
        assertTrue("the rows must be gone", rows.isEmpty())
        assertTrue("the queue must be cleared", queueCleared)
        assertTrue("the cursor must be cleared", cursorCleared)
        assertTrue("the tombstones must be cleared", tombstonesCleared)
        assertFalse("the marker must be cleared", markers.signInClearMarkerIsSet())
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `W2 with the rows gone and the owner absent the owner comes from the known stored session`() {
        markers.setSignInClearMarker()
        rows.clear()
        identity = { PreviousIdentity.Known(7L) }
        assertTrue(finishes())
        assertEquals(OwnerState.Known(7L), ownerFile.read())
        assertFalse(markers.signInClearMarkerIsSet())
    }

    @Test
    fun `W3 an owner already written with the marker still set is idempotent`() {
        markers.setSignInClearMarker()
        ownerFile.write(7L)
        identity = { PreviousIdentity.Known(7L) }
        assertTrue(finishes())
        assertEquals(OwnerState.Known(7L), ownerFile.read())
        assertFalse(markers.signInClearMarkerIsSet())
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a stored session of unknown identity leaves the owner absent`() {
        markers.setSignInClearMarker()
        ownerFile.write(3L)
        identity = { PreviousIdentity.Unknown }
        assertTrue(finishes())
        assertEquals(OwnerState.None, ownerFile.read())
        assertFalse(markers.signInClearMarkerIsSet())
    }

    @Test
    fun `a stored record that cannot be read leaves the marker set and skips the backfill`() {
        markers.setSignInClearMarker()
        ownerFile.write(3L)
        identity = { throw IllegalStateException("the vault cannot be read") }
        assertTrue("the backfill must be skipped while the marker is set", finishes())
        assertTrue("the marker must stay set", markers.signInClearMarkerIsSet())
        assertEquals("the owner must not be guessed", OwnerState.Known(3L), ownerFile.read())
        assertTrue("the rows are cleared before the read, so they stay gone", rows.isEmpty())
    }

    @Test
    fun `W-after-history-clear a crash between the history clear and the owner write ends with B as owner and an empty table`() {
        markers.setSignInClearMarker()
        rows.addAll(listOf("b-note-1", "b-note-2"))
        // The first start dies between the history clear and the owner write: the stored record
        // cannot be read, so the finish leaves the marker set and guesses no owner.
        var readable = false
        identity = {
            if (!readable) throw IllegalStateException("the record cannot be read yet")
            PreviousIdentity.Known(2L)
        }
        assertTrue("the first start must skip the backfill", finishes())
        assertTrue("the rows must be cleared by the first start", rows.isEmpty())
        assertTrue("the marker must stay set after the crash", markers.signInClearMarkerIsSet())
        assertEquals(OwnerState.None, ownerFile.read())
        // The next start finishes the clear: B is the owner and the table is empty.
        readable = true
        assertTrue(finishes())
        assertEquals(OwnerState.Known(2L), ownerFile.read())
        assertTrue(rows.isEmpty())
        assertFalse(markers.signInClearMarkerIsSet())
    }

    @Test
    fun `no marker set finishes nothing and lets the backfill run`() {
        assertFalse(finishes())
        assertEquals(2, rows.size)
        assertFalse(queueCleared)
        assertFalse(markers.signInClearMarkerIsSet())
    }

    @Test
    fun `the sign-out clear still finishes through the start-up call`() {
        markers.setSignOutClearMarker()
        assertTrue(finishes())
        assertTrue(queueCleared)
        assertTrue(cursorCleared)
        assertTrue(tombstonesCleared)
        assertFalse(markers.signOutClearMarkerIsSet())
        assertFalse("the sign-in marker was never set", markers.signInClearMarkerIsSet())
        assertEquals(OwnerState.None, ownerFile.read())
        assertTrue("T5: sign-out leaves the rows, the intent of F7", rows.size == 2)
    }
}
