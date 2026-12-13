package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import org.junit.Assert.assertEquals
import org.junit.Test

/** 409 parks row, drain continues, later drains not blocked. */
class SyncConflict409Test {

    private val rig = PortRig()

    private fun conflict() = PermanentRefusalException(PermanentRefusalException.CONFLICT_409, "key version conflict")

    /** A failure here means a 409 does NOT park, or the drain stops, or later rows are not pushed. */
    @Test
    fun `a 409 mid-drain parks the row and the drain continues to later rows`() {
        rig.keys.version = 2
        rig.queue(clientId(1), clientId(2), clientId(3))
        rig.uploader.thenThrow(conflict()) // first row (id 1) gets 409
        rig.uploader.script(UploadOutcome.CONFIRMED) // second row (id 2) succeeds, third gets default CONFIRMED

        val report = rig.push()

        assertEquals("android_sync: 409 parks row 1, rows 2 and 3 pushed", SyncReport(2, 0, 1), report)
        assertEquals("android_sync: id 1 is parked", 1, rig.database.parkedCount())
        assertEquals("android_sync: parked reason stored", "key version conflict", rig.database.parkedReason(clientId(1)))
        assertEquals("android_sync: rows 2 and 3 pushed and removed, parked row 1 stays queued", listOf(clientId(1)), rig.database.queuedIds())
    }

    /** A failure here means a later drain is blocked by a refused-version memory (the old behaviour). */
    @Test
    fun `a later drain does not stop at once after a 409 parks its row`() {
        rig.keys.version = 2
        rig.queue(clientId(1))
        rig.uploader.thenThrow(conflict())

        val first = rig.push()

        assertEquals("android_sync: first drain parks the row", SyncReport(0, 0, 1), first)
        assertEquals("android_sync: row is parked", 1, rig.database.parkedCount())

        // Second drain - same version, but the parked row should not block
        rig.uploader.script(UploadOutcome.CONFIRMED)

        val second = rig.push()

        // The parked row is NOT in the drain (head skips parked), so with no other rows
        // the second drain reports 0 pushed, 0 failed, 0 parked.
        // The key point: it does NOT return SyncReport(0, 1, 0) from a refused-version block.
        assertEquals("android_sync: second drain is empty (parked row skipped), not blocked", SyncReport(0, 0, 0), second)
        assertEquals("android_sync: uploader NOT called on second drain (no rows to push)", 1, rig.log.count("upload"))
    }

    /** A failure here means the parked row is not skipped by the drain. */
    @Test
    fun `a resaved row replaces its parked row and is pushed`() {
        rig.keys.version = 2
        rig.queue(clientId(1))
        rig.uploader.thenThrow(conflict())
        rig.push() // parks id 1

        // Re-queue a new row at the same id (resave rule: unparks and replaces)
        rig.queue(clientId(1))
        rig.uploader.script(UploadOutcome.CONFIRMED)

        val report = rig.push()

        assertEquals("android_sync: resaved row is pushed and confirmed", SyncReport(1, 0, 0), report)
        assertEquals("android_sync: row is gone", emptyList<String>(), rig.database.queuedIds())
        assertEquals("android_sync: parked count is zero after confirmed push", 0, rig.database.parkedCount())
    }
}