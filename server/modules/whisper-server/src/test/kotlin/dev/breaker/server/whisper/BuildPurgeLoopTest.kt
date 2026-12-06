package dev.breaker.server.whisper

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobPolicy
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.worker.Pause
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * main() builds its purge loop through buildPurgeLoop, which must purge the finished rows of the
 * store it is given: a finished row past the window is deleted on the loop's first tick and a
 * young one stays. A loop wired to the wrong purge (or none) leaves the old row and goes red.
 */
internal class BuildPurgeLoopTest : TempDatabaseTest() {

    @Test
    fun `the first tick of the built loop deletes a finished row past the window and keeps a young one`() = runBlocking {
        val temp = openTemp()
        val clock = MutableClock(JobFixtures.START)
        val store = JobFixtures.store(temp, clock)
        val old: Long = JobFixtures.failedJob(store, 1L, "old failure")
        clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))
        val young: Long = JobFixtures.doneJob(store, 1L, "young result")
        val firstPause = CompletableDeferred<Unit>()
        val holdAtFirstPause = Pause { _ ->
            firstPause.complete(Unit)
            awaitCancellation()
        }

        val job = launch { buildPurgeLoop(store, holdAtFirstPause).run() }
        withTimeout(10_000L) { firstPause.await() }
        job.cancel()
        job.join()

        val ids: List<Long> = inTransaction(temp) { connection ->
            TestDatabases.longs(connection, "SELECT id FROM jobs ORDER BY id")
        }
        assertEquals("whisper-server: only the young row may be left (old was $old)", listOf(young), ids)
    }
}
