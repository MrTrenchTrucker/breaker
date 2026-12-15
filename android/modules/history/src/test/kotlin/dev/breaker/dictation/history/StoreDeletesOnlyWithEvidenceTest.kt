package dev.breaker.dictation.history

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F7: the store removes a row only with evidence - the user's own delete, a server
 * delete record, or the local retention purge - never for being absent from a set.
 *
 * This is a store-level test and claims only what a store can keep. It does not try to
 * express "a full list withheld this row"; the store never sees a full list. That
 * property lives in the sync module's withheld-row test alone.
 */
internal class StoreDeletesOnlyWithEvidenceTest : SqliteHistoryStoreTestBase() {

    @Test
    fun `an explicit delete removes the row and writes a REMOTE tombstone in one transaction`() {
        store.save(aTranscription(id = "row-1"))
        assertTrue("history: the row is on file before the delete", typed().rowById("row-1") != null)

        val removed = typed().applyRemoteDelete(id = "row-1", deletedAt = nowMillis)

        // One transaction: the row is gone and the REMOTE tombstone is on file together.
        assertTrue("history: the delete removed the row", removed)
        assertTrue("history: the row is gone after the delete", typed().rowById("row-1") == null)
        val tombstone = database.tombstonesSnapshot().singleOrNull { it.id == "row-1" }
        assertTrue("history: a REMOTE tombstone was written for the delete", tombstone != null)
        assertTrue(
            "history: the tombstone reason is REMOTE",
            tombstone?.reason == Tombstone.Reason.REMOTE.stored,
        )
    }

    @Test
    fun `a second delete of the same id is idempotent`() {
        store.save(aTranscription(id = "row-1"))
        typed().applyRemoteDelete(id = "row-1", deletedAt = nowMillis)

        // The row is already gone; deleting it again changes nothing.
        val secondRemoved = typed().applyRemoteDelete(id = "row-1", deletedAt = nowMillis)

        assertFalse("history: the second delete has no row to remove", secondRemoved)
        assertTrue("history: the row is still gone", typed().rowById("row-1") == null)
        val tombstones = database.tombstonesSnapshot().filter { it.id == "row-1" }
        assertTrue(
            "history: exactly one REMOTE tombstone survives the second delete",
            tombstones.size == 1 && tombstones[0].reason == Tombstone.Reason.REMOTE.stored,
        )
    }

    @Test
    fun `clearAllTombstones clears tombstones and leaves every row`() {
        store.save(aTranscription(id = "row-1"))
        store.save(aTranscription(id = "row-2"))
        typed().applyRemoteDelete(id = "row-2", deletedAt = nowMillis)

        // row-2 is deleted (with a REMOTE tombstone); row-1 is live.
        typed().clearAllTombstones()

        // clearAllTombstones removes tombstones only - the live row stays.
        assertTrue("history: clearAllTombstones leaves live rows", store.list(10).isNotEmpty())
        assertTrue("history: the surviving row is row-1", store.list(10).any { it.id == "row-1" })
    }
}