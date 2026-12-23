package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What a 409 on a push leaves on the phone: the reason with the key version of that push, and the
 * resave mark, which the server needs again when the row is sent at a newer key version.
 */
class KeyConflictParkTest {

    private val rig = PortRig()

    private fun refusal(status: Int, word: String) = PermanentRefusalException(status, word)

    /** A failure here means the reason names no version, or the version of the port at another moment. */
    @Test
    fun `a 409 parks the row with the key version of that push`() {
        rig.keys.version = 2
        rig.queue(clientId(1))
        rig.uploader.thenThrow(refusal(409, "conflict"))
        rig.uploader.onUpload = { rig.keys.version = 3 }

        rig.push()

        assertEquals("android_sync: the version the push carries", 2, rig.uploader.received.single().keyVersion)
        assertEquals("android_sync: the reason names that version", "conflict at key version 2", rig.database.parkedReason(clientId(1)))
    }

    /** A failure here means a take waits for a sign-in when the process ended before the step that puts it back. */
    @Test
    fun `a drain puts a take refused at a lower key version back and sends it once`() {
        rig.keys.version = 1
        rig.queue(clientId(1))
        rig.uploader.thenThrow(refusal(409, "conflict"))
        rig.push()
        rig.keys.version = 2

        assertEquals("android_sync: the drain alone sends it", SyncReport(1, 0, 0), rig.push())

        assertEquals("android_sync: one push at each version", listOf(1, 2), rig.uploader.received.map { it.keyVersion })
        assertEquals("android_sync: nothing waits", 0, rig.service.waitingTakes())
    }

    /** A failure here means a refused take is sent again in every drain. */
    @Test
    fun `a drain leaves a take refused at the present key version parked`() {
        rig.keys.version = 2
        rig.queue(clientId(1))
        rig.uploader.thenThrow(refusal(409, "conflict"))
        rig.push()

        rig.push()

        assertEquals("android_sync: one push", 1, rig.uploader.received.size)
        assertEquals("android_sync: the take stays parked", 1, rig.service.conflictTakes())
    }

    /** A failure here means a row whose reason names no version is never tried again, or is tried in every drain. */
    @Test
    fun `a row with the bare word goes out once at the next drain and then carries the version`() {
        rig.keys.version = 2
        rig.queue(clientId(1))
        rig.database.parkRow(clientId(1), "conflict")
        rig.uploader.thenThrow(refusal(409, "conflict"))

        assertEquals("android_sync: the drain tries it", SyncReport(0, 0, 1), rig.push())
        assertEquals("android_sync: the reason names the version", "conflict at key version 2", rig.database.parkedReason(clientId(1)))

        assertEquals("android_sync: the next drain leaves it", SyncReport(0, 0, 0), rig.push())
        assertEquals("android_sync: one push", listOf(2), rig.uploader.received.map { it.keyVersion })
        assertEquals("android_sync: the take stays parked", 1, rig.service.conflictTakes())
    }

    /** A failure here means a refused body is taken for a key conflict. */
    @Test
    fun `a 400 keeps the word of the server`() {
        rig.keys.version = 2
        rig.queue(clientId(1))
        rig.uploader.thenThrow(refusal(400, "conflict-like"))

        rig.push()

        assertEquals("android_sync: the word is stored as it is", "conflict-like", rig.database.parkedReason(clientId(1)))
    }

    /** A failure here means the server takes the second push for a deleted id as done, and the take is lost. */
    @Test
    fun `a take that carries the resave mark carries it again after a 409`() {
        rig.keys.version = 1
        rig.service.enqueue(aTranscription(clientId(1)), true)
        rig.uploader.thenThrow(refusal(409, "conflict"))
        rig.push()
        rig.keys.version = 2
        rig.service.requeueKeyConflicts()

        rig.push()

        assertEquals("android_sync: both pushes carry the mark", listOf<Boolean?>(true, true), rig.uploader.received.map { it.resave })
        assertFalse("android_sync: a confirmed push leaves no mark", rig.database.takeResave(clientId(1)))
    }

    /** A failure here means a plain save is marked as a re-save, which would bring back a deleted record. */
    @Test
    fun `a take without the mark gets none from a 409`() {
        rig.keys.version = 1
        rig.queue(clientId(1))
        rig.uploader.thenThrow(refusal(409, "conflict"))
        rig.push()
        rig.keys.version = 2
        rig.service.requeueKeyConflicts()

        rig.push()

        assertEquals("android_sync: the take is sent again", 2, rig.uploader.received.size)
        assertNull("android_sync: with no mark", rig.uploader.received.last().resave)
    }

    /** A failure here means a mark is kept for a row that is refused for good. */
    @Test
    fun `a 400 keeps no resave mark`() {
        rig.keys.version = 1
        rig.service.enqueue(aTranscription(clientId(1)), true)
        rig.uploader.thenThrow(refusal(400, "bad_request"))

        rig.push()

        assertFalse("android_sync: the mark is consumed", rig.database.takeResave(clientId(1)))
    }

    /** A failure here means a delete made during the push leaves a mark behind that outlives its row. */
    @Test
    fun `a delete made during the refused push leaves no resave mark`() {
        rig.keys.version = 1
        rig.service.enqueue(aTranscription(clientId(1)), true)
        rig.uploader.thenThrow(refusal(409, "conflict"))
        rig.uploader.onUpload = { rig.service.enqueueDelete(clientId(1)) }

        rig.push()

        assertFalse("android_sync: the delete wins over the mark", rig.database.takeResave(clientId(1)))
    }
}
