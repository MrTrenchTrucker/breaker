package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.HeldSnapshot
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.worker.PurgeLoop
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The purge tick retries a checkpoint that did not finish. A completed job and then a purge, both under
 * a held read snapshot, leave the erased result text in the -wal file; a later tick that deletes nothing
 * must finish that checkpoint once the snapshot is gone. A tick with nothing to delete and nothing pending
 * must not checkpoint at all.
 */
internal class PurgeCheckpointRetryTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)
    private val markerBytes: ByteArray = JobFixtures.MARKER_RESULT.toByteArray(Charsets.US_ASCII)

    private fun walFile(temp: TempDatabase): File = File(temp.file.toString() + "-wal")

    private fun walName(temp: TempDatabase): String = walFile(temp).name

    @Test
    fun `a purge under a held snapshot is retried by a later tick that deletes nothing`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val reader = HeldSnapshot.open(temp.file)
        try {
            runBlocking { withTimeout(TIMEOUT_MS) { JobFixtures.doneJob(store, 1L, JobFixtures.MARKER_RESULT) } }
            assertTrue(
                "whisper-server: control, the completed result must be in the -wal file while the snapshot is held",
                TestDatabases.filesHolding(temp, markerBytes).contains(walName(temp)),
            )
            assertTrue(
                "whisper-server: the checkpoint blocked at the completion must be pending",
                temp.db.hasPendingCheckpoint(),
            )

            clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))
            val deleted = runBlocking { withTimeout(TIMEOUT_MS) { store.purgeFinished() } }

            assertEquals("whisper-server: the purge must delete the one finished job", 1, deleted)
            assertTrue(
                "whisper-server: the purge's blocked checkpoint must leave the text in the -wal file",
                TestDatabases.filesHolding(temp, markerBytes).contains(walName(temp)),
            )
            assertTrue(
                "whisper-server: the purge's blocked checkpoint must stay pending",
                temp.db.hasPendingCheckpoint(),
            )
        } finally {
            HeldSnapshot.release(reader)
        }

        clock.advance(PurgeLoop.INTERVAL)
        val laterTick = runBlocking { withTimeout(TIMEOUT_MS) { store.purgeFinished() } }

        assertEquals("whisper-server: the later tick must delete nothing", 0, laterTick)
        assertEquals(
            "whisper-server: once the snapshot is gone the later tick must erase the text from every file",
            emptyList<String>(),
            TestDatabases.filesHolding(temp, markerBytes),
        )
        assertEquals("whisper-server: the -wal file must be empty after the retried checkpoint", 0L, walFile(temp).length())
        assertFalse("whisper-server: the retried checkpoint must clear the pending mark", temp.db.hasPendingCheckpoint())
    }

    @Test
    fun `a tick with nothing to delete and nothing pending does no checkpoint work`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking { store.enqueue(1L, JobFixtures.audio(1)) }
        val walBefore = walFile(temp).length()
        assertTrue("whisper-server: precondition, the committed enqueue must be in the -wal file, length $walBefore", walBefore > 0L)
        assertFalse("whisper-server: precondition, nothing may be pending", temp.db.hasPendingCheckpoint())

        val deleted = runBlocking { withTimeout(TIMEOUT_MS) { store.purgeFinished() } }

        assertEquals("whisper-server: a queued job is not finished, so the tick must delete nothing", 0, deleted)
        assertEquals(
            "whisper-server: a tick with nothing to delete and nothing pending must leave the -wal file alone",
            walBefore,
            walFile(temp).length(),
        )
        // Control: a checkpoint on the same log does empty it, so the length above can show one.
        assertTrue(
            "whisper-server: control, a checkpoint must finish on the same log",
            runBlocking { temp.db.checkpointTruncate() },
        )
        assertEquals("whisper-server: control, the -wal file must be empty after a checkpoint", 0L, walFile(temp).length())
    }

    private companion object {
        /** A safety net for a checkpoint that waits out the 5 s busy timeout while the snapshot is held. */
        const val TIMEOUT_MS = 60_000L
    }
}
