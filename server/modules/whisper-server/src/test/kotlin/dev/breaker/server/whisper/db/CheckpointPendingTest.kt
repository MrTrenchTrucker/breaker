package dev.breaker.server.whisper.db

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A checkpoint that a held read snapshot blocks reports false and stays pending until a checkpoint
 * finishes. Each test holds the snapshot while its first checkpoint runs, so that checkpoint cannot
 * finish; the snapshot is released before the next checkpoint.
 */
internal class CheckpointPendingTest : TempDatabaseTest() {

    @Test
    fun `a checkpoint that a held snapshot blocks reports false and stays pending`() {
        val temp = openTemp()
        val reader = HeldSnapshot.open(temp.file)
        try {
            inTransaction(temp) { connection -> TestDatabases.insertJobRow(connection, TestDatabases.validJobRow()) }

            val finished = runBlocking { withTimeout(TIMEOUT_MS) { temp.db.checkpointTruncate() } }

            assertFalse(
                "whisper-server: a checkpoint under a held read snapshot must report that it did not finish",
                finished,
            )
            assertTrue(
                "whisper-server: a checkpoint that did not finish must stay pending",
                temp.db.hasPendingCheckpoint(),
            )
        } finally {
            HeldSnapshot.release(reader)
        }
    }

    @Test
    fun `a checkpoint after the snapshot is released finishes and clears the pending mark`() {
        val temp = openTemp()
        val walPath = File(temp.file.toString() + "-wal")
        val reader = HeldSnapshot.open(temp.file)
        try {
            inTransaction(temp) { connection -> TestDatabases.insertJobRow(connection, TestDatabases.validJobRow()) }
            val blocked = runBlocking { withTimeout(TIMEOUT_MS) { temp.db.checkpointTruncate() } }
            assertFalse("whisper-server: precondition, the checkpoint must be blocked by the held snapshot", blocked)
        } finally {
            HeldSnapshot.release(reader)
        }
        assertTrue(
            "whisper-server: precondition, the blocked checkpoint must be pending",
            temp.db.hasPendingCheckpoint(),
        )
        assertTrue(
            "whisper-server: precondition, the -wal file must still hold the frames of the blocked checkpoint",
            walPath.length() > 0L,
        )

        val finished = runBlocking { withTimeout(TIMEOUT_MS) { temp.db.checkpointTruncate() } }

        assertTrue("whisper-server: a checkpoint with no held snapshot must finish", finished)
        assertFalse("whisper-server: a finished checkpoint must clear the pending mark", temp.db.hasPendingCheckpoint())
        assertEquals("whisper-server: the -wal file must be empty after the finished checkpoint", 0L, walPath.length())
    }

    private companion object {
        /** A safety net for a checkpoint that waits out the 5 s busy timeout while the snapshot is held. */
        const val TIMEOUT_MS = 60_000L
    }
}
