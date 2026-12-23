package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The rows parked for a key conflict: which rows a newer key version puts back in the queue, which
 * rows stay parked, and what the counts for a screen say. The rules run on the in-memory double, and
 * the last test runs them on the real SQL.
 */
class KeyConflictRowsTest {

    private val rig = PortRig()

    private fun conflict() = PermanentRefusalException(PermanentRefusalException.CONFLICT_409, "conflict")

    /** Queues [id] and parks it with [reason]. */
    private fun park(id: String, reason: String) {
        rig.queue(id)
        rig.database.parkRow(id, reason)
    }

    /** A failure here means a take refused before a password change is never sent, or changes on its way back. */
    @Test
    fun `a newer key version puts the refused take back and the next drain sends it`() {
        rig.keys.version = 1
        rig.queue(clientId(1))
        val before = rig.database.queued().single()
        rig.uploader.thenThrow(conflict())
        rig.push()
        rig.keys.version = 2

        assertEquals("android_sync: the refused take goes back", 1, rig.service.requeueKeyConflicts())

        val after = rig.database.queued().single()
        assertNull("android_sync: the row is live again", rig.database.parkedReason(clientId(1)))
        assertEquals("android_sync: the row keeps its seq", before.seq, after.seq)
        assertEquals("android_sync: the row keeps its id", before.clientId, after.clientId)
        assertEquals("android_sync: the row keeps its text", before.text, after.text)
        assertEquals("android_sync: the next drain sends it", SyncReport(1, 0, 0), rig.push())
        assertEquals("android_sync: sealed at the newer version", 2, rig.uploader.received.last().keyVersion)
    }

    /** A failure here means a take the server keeps refusing is sent again at every start. */
    @Test
    fun `a take refused again at the same key version stays parked until the version rises`() {
        rig.keys.version = 1
        rig.queue(clientId(1))
        rig.uploader.thenThrow(conflict())
        rig.uploader.thenThrow(conflict())
        rig.push()
        assertEquals("android_sync: nothing goes back at the version that is refused", 0, rig.service.requeueKeyConflicts())
        rig.keys.version = 2
        assertEquals("android_sync: the first call at the newer version", 1, rig.service.requeueKeyConflicts())
        rig.push()

        assertEquals("android_sync: the reason carries the newer version", "conflict at key version 2", rig.database.parkedReason(clientId(1)))
        assertEquals("android_sync: a repeated call changes nothing", 0, rig.service.requeueKeyConflicts())
        assertEquals("android_sync: the row stays parked", 1, rig.database.parkedCount())
        rig.keys.version = 3
        assertEquals("android_sync: the next version puts it back", 1, rig.service.requeueKeyConflicts())
    }

    /** A failure here means a row parked by an earlier build stays on the phone for good. */
    @Test
    fun `a row with the bare reason goes back`() {
        park(clientId(1), "conflict")
        rig.keys.version = 1

        assertEquals("android_sync: the bare reason names no version, so it goes back", 1, rig.service.requeueKeyConflicts())
        assertNull("android_sync: the row is live again", rig.database.parkedReason(clientId(1)))
    }

    /** A failure here means versions are compared as text, so version 9 sorts above version 10. */
    @Test
    fun `key versions are compared as numbers`() {
        park(clientId(1), "conflict at key version 9")
        park(clientId(2), "conflict at key version 11")
        rig.keys.version = 10

        assertEquals("android_sync: only the lower version goes back", 1, rig.service.requeueKeyConflicts())
        assertNull("android_sync: version 9 goes back at 10", rig.database.parkedReason(clientId(1)))
        assertEquals("android_sync: version 11 stays at 10", "conflict at key version 11", rig.database.parkedReason(clientId(2)))
    }

    /** A failure here means a row the server refuses for its content is sent again, or is counted as a key conflict. */
    @Test
    fun `a row parked for any other reason is never touched`() {
        val reasons = listOf(
            "bad_request", "payload_too_large", "key version conflict", "conflicts", "a conflict", "",
            "conflict at key version ", "conflict at key version x", "conflict at key version -1",
            "conflict at key version 0", "conflict at key version 02", "conflict at key version 1 or so",
        )
        reasons.forEachIndexed { index, reason -> park(clientId(index + 1), reason) }
        rig.keys.version = 5

        assertEquals("android_sync: no such row goes back", 0, rig.service.requeueKeyConflicts())
        assertEquals("android_sync: every reason is unchanged", reasons, rig.database.queuedIds().map { rig.database.parkedReason(it) })
        assertEquals("android_sync: none is a key conflict", 0, rig.service.conflictTakes())
        assertEquals("android_sync: none can be sent", 0, rig.service.waitingTakes())
    }

    /** A failure here means a phone with no keys puts rows back that it cannot send. */
    @Test
    fun `without keys nothing goes back`() {
        park(clientId(1), "conflict")
        rig.keys.version = 0
        val commits = rig.database.commits
        assertEquals("android_sync: a port with no keys", 0, rig.service.requeueKeyConflicts())
        assertEquals("android_sync: the queue is not written", commits, rig.database.commits)
        assertEquals("android_sync: the row stays parked", "conflict", rig.database.parkedReason(clientId(1)))

        val bare = ServiceRig(sealed = false)
        bare.queue(clientId(1))
        bare.database.parkRow(clientId(1), "conflict")
        assertEquals("android_sync: no port at all", 0, bare.service.requeueKeyConflicts())
        assertEquals("android_sync: the row stays parked with no port", "conflict", bare.database.parkedReason(clientId(1)))
    }

    /** A failure here means a crash half way leaves some rows back and some parked. */
    @Test
    fun `all rows go back in a single transaction`() {
        park(clientId(1), "conflict")
        park(clientId(2), "conflict at key version 1")
        rig.keys.version = 2
        val commits = rig.database.commits

        assertEquals("android_sync: both rows go back", 2, rig.service.requeueKeyConflicts())
        assertEquals("android_sync: a single commit holds both", commits + 1, rig.database.commits)
    }

    /** A failure here means a delete is counted as a take or goes back as a save. */
    @Test
    fun `deletes are not takes`() {
        rig.keys.version = 5
        rig.service.enqueueDelete(clientId(1))
        rig.service.enqueueDelete(clientId(2))
        rig.database.parkRow(clientId(2), "conflict")

        assertEquals("android_sync: no delete is a waiting take", 0, rig.service.waitingTakes())
        assertEquals("android_sync: no delete is a refused take", 0, rig.service.conflictTakes())
        assertEquals("android_sync: no delete goes back", 0, rig.service.requeueKeyConflicts())
        assertEquals("android_sync: the parked delete keeps its reason", "conflict", rig.database.parkedReason(clientId(2)))
    }

    /** A failure here means Home or the sign-out note shows a wrong number of takes. */
    @Test
    fun `the counts hold live saves and key conflicts`() {
        assertEquals("android_sync: an empty queue has no waiting take", 0, rig.service.waitingTakes())
        rig.queue(clientId(1))
        park(clientId(2), "conflict")
        park(clientId(3), "conflict at key version 4")
        park(clientId(4), "bad_request")
        rig.service.enqueueDelete(clientId(5))

        assertEquals("android_sync: the live save and both key conflicts wait", 3, rig.service.waitingTakes())
        assertEquals("android_sync: both key conflicts are refused takes", 2, rig.service.conflictTakes())
    }

    /** A failure here means the statements behind the rules do something else on a real SQLite. */
    @Test
    fun `the rules hold on the real SQL`() {
        val sqlite = DesktopSqlite()
        try {
            val db = JdbcSyncQueueDatabase(sqlite)
            val keys = FakeRecordKeys()
            val uploader = ScriptedUploader()
            val service = QueuedSyncService(database = db, uploader = uploader, probe = ScriptedProbe(true), recordKeys = keys)
            listOf(1, 2, 3).forEach { service.enqueue(aTranscription(clientId(it))) }
            service.enqueueDelete(clientId(4))
            db.parkRow(clientId(1), "conflict at key version 1")
            db.parkRow(clientId(2), "bad_request")
            db.parkRow(clientId(4), "conflict")
            keys.version = 1
            uploader.thenThrow(conflict())
            assertEquals("android_sync: the live row is refused", SyncReport(0, 0, 1), service.pushPending())
            assertEquals("android_sync: takes that wait", 2, service.waitingTakes())
            assertEquals("android_sync: takes refused for the keys", 2, service.conflictTakes())
            keys.version = 2

            assertEquals("android_sync: both conflicts go back", 2, service.requeueKeyConflicts())
            assertEquals("android_sync: the refused body stays parked", "bad_request", db.parkedReason(clientId(2)))
            assertEquals("android_sync: the parked delete stays parked", "conflict", db.parkedReason(clientId(4)))
            assertEquals("android_sync: the drain sends both", SyncReport(2, 0, 0), service.pushPending())
            assertEquals("android_sync: in the order of the queue", listOf(clientId(3), clientId(1), clientId(3)), uploader.received.map { it.clientId })
        } finally {
            sqlite.close()
        }
    }
}
