package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [JobStore.purgeFinished] deletes every finished row (done or failed) whose finish time is at
 * least the result window old, so neither an un-fetched result nor a job row stays forever.
 * Queued and processing rows are never touched, and an id is never handed out again.
 */
internal class JobStorePurgeFinishedTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)

    private fun ids(temp: TempDatabase): List<Long> =
        inTransaction(temp) { connection -> TestDatabases.longs(connection, "SELECT id FROM jobs ORDER BY id") }

    @Test
    fun `one millisecond before the window nothing is deleted`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val done: Long = runBlocking { JobFixtures.doneJob(store, 1L, "young result") }
        val failed: Long = runBlocking { JobFixtures.failedJob(store, 1L, "young error") }
        val before: List<String> = inTransaction(temp) { connection -> JobFixtures.snapshot(connection) }
        clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS - 1L))

        val deleted: Int = runBlocking { store.purgeFinished() }

        assertEquals("whisper-server: a finished row inside the window must not be deleted", 0, deleted)
        assertEquals("whisper-server: both young rows must stay", listOf(done, failed), ids(temp))
        assertEquals(
            "whisper-server: a purge with nothing to delete must change no column of any row",
            before,
            inTransaction(temp) { connection -> JobFixtures.snapshot(connection) },
        )
    }

    @Test
    fun `at exactly the window a done and a failed row are deleted and answer not found`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val done: Long = runBlocking { JobFixtures.doneJob(store, 1L, "never fetched") }
        val failed: Long = runBlocking { JobFixtures.failedJob(store, 1L, "the service failed") }
        clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))

        val deleted: Int = runBlocking { store.purgeFinished() }

        assertEquals("whisper-server: both finished rows at the window must be deleted", 2, deleted)
        assertEquals("whisper-server: no row may be left", emptyList<Long>(), ids(temp))
        assertSame("whisper-server: a purged done job must be unknown", JobPoll.NotFound, runBlocking { store.fetch(done, 1L) })
        assertSame("whisper-server: a purged failed job must be unknown", JobPoll.NotFound, runBlocking { store.fetch(failed, 1L) })
    }

    @Test
    fun `the configured window is used, not the default`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, ttlMs = 5_000L)
        runBlocking { JobFixtures.doneJob(store, 1L, "short window") }
        clock.advance(Duration.ofMillis(5_000L))

        val deleted: Int = runBlocking { store.purgeFinished() }

        assertEquals("whisper-server: the purge must judge age by the store's configured window", 1, deleted)
    }

    @Test
    fun `queued and processing rows are never deleted however old`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val processing: Long = runBlocking { JobFixtures.claimed(store, 1L).job.id }
        val queued: Long = runBlocking { store.enqueue(2L, JobFixtures.audio(2)) }
        clock.advance(Duration.ofDays(30))

        val deleted: Int = runBlocking { store.purgeFinished() }

        assertEquals("whisper-server: an unfinished row must never be deleted", 0, deleted)
        assertEquals("whisper-server: both unfinished rows must stay", listOf(processing, queued), ids(temp))
    }

    @Test
    fun `an older finished row goes while a younger one stays`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val older: Long = runBlocking { JobFixtures.doneJob(store, 1L, "finished first") }
        clock.advance(Duration.ofMinutes(11))
        val younger: Long = runBlocking { JobFixtures.failedJob(store, 1L, "finished later") }

        val deleted: Int = runBlocking { store.purgeFinished() }

        assertEquals("whisper-server: only the row past the window may be deleted", 1, deleted)
        assertEquals("whisper-server: the younger row must stay", listOf(younger), ids(temp))
        assertTrue("whisper-server: the older row must be gone", older !in ids(temp))
    }

    @Test
    fun `an id is never handed out again after its row was deleted`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val first: Long = runBlocking { JobFixtures.doneJob(store, 1L, "first") }
        val last: Long = runBlocking { JobFixtures.doneJob(store, 1L, "last") }
        clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))
        assertEquals("whisper-server: the fixture rows must be deleted first", 2, runBlocking { store.purgeFinished() })

        val next: Long = runBlocking { store.enqueue(1L, JobFixtures.audio(3)) }

        assertTrue("whisper-server: a new id ($next) must be above every deleted one ($first, $last)", next > last)
    }

    @Test
    fun `a deleted result leaves no copy in the database files`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking { JobFixtures.doneJob(store, 1L, JobFixtures.MARKER_RESULT) }
        clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))

        runBlocking { store.purgeFinished() }

        assertEquals(
            "whisper-server: the deleted result must not stay readable in the database or its log",
            emptyList<String>(),
            TestDatabases.filesHolding(temp, JobFixtures.MARKER_RESULT.toByteArray(Charsets.US_ASCII)),
        )
    }
}
