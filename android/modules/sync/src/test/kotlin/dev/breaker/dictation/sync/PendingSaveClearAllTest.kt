package dev.breaker.dictation.sync

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Sign-out clear must clear the queue and both marker tables (pending_save and pending_resave). */
class PendingSaveClearAllTest {

    private val sqlite = DesktopSqlite()
    private val db = JdbcSyncQueueDatabase(sqlite)

    @After
    fun closeDatabase() = sqlite.close()

    @Test
    fun `clearAll clears the queue and both marker tables`() {
        db.insertIfAbsent(clientId(1), "text", "local", "small.en", 1_200L, 100L)
        db.markPendingSave(clientId(1), 7L)
        db.markPendingSave(clientId(2), 8L)
        db.markResave(clientId(3))
        db.markResave(clientId(4))
        assertEquals("android_sync: one row queued", 1, db.count())
        assertEquals("android_sync: two pending_save markers present", 2, db.pendingSaveIds(1000, null).size)

        db.clearAll()

        assertEquals("android_sync: the queue is empty after clearAll", 0, db.count())
        assertEquals("android_sync: pending_save is empty after clearAll", 0, db.pendingSaveIds(1000, null).size)
        assertTrue("android_sync: no pending_save marker survives sign-out", db.pendingSaveIds(1000, null).isEmpty())
        assertFalse("android_sync: the resave mark is gone after clearAll", db.takeResave(clientId(3)))
        assertFalse("android_sync: the second resave mark is gone after clearAll", db.takeResave(clientId(4)))
    }

    /** Drops the pending_resave entry from the shared list: clearAll then leaves the mark behind, so
     * the resave marks survive sign-out and this test is red. Kills the "CLEAR_ALL_STATEMENTS drops
     * DELETE_ALL_PENDING_RESAVE" mutant by name. */
    @Test
    fun `clearAll clears the pending_resave markers`() {
        assertTrue("android_sync: the first resave mark is written", db.markResave(clientId(1)))
        assertTrue("android_sync: the second resave mark is written", db.markResave(clientId(2)))

        db.clearAll()

        assertFalse("android_sync: the resave mark is gone after clearAll", db.takeResave(clientId(1)))
        assertFalse("android_sync: the second resave mark is gone after clearAll", db.takeResave(clientId(2)))
    }

    /** The shared list both implementations iterate must contain the queue and both marker-table
     * deletes, in order. Kills the "CLEAR_ALL_STATEMENTS drops DELETE_ALL_PENDING_RESAVE" mutant. */
    @Test
    fun `the shared clear list contains the queue and both marker deletes in order`() {
        assertEquals(
            "android_sync: CLEAR_ALL_STATEMENTS must clear the queue then the pending_save then the pending_resave markers",
            listOf(SyncQueueSql.DELETE_ALL_QUEUE, SyncQueueSql.DELETE_ALL_PENDING_SAVE, SyncQueueSql.DELETE_ALL_PENDING_RESAVE),
            SyncQueueSql.CLEAR_ALL_STATEMENTS,
        )
    }
}
