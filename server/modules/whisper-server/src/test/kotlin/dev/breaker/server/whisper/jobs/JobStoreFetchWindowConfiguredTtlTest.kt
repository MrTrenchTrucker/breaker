package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A store built with a configured result TTL keeps its fetch window at exactly that TTL, counted from
 * the finish time: the result is served one millisecond before it and gone at the TTL. The other fetch
 * tests build the store with the default TTL only.
 */
internal class JobStoreFetchWindowConfiguredTtlTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)
    private val ttlMs = 5_000L

    // The job is claimed, then finished this much later. A window counted from the claim time ends
    // early, so the one-millisecond-before test below fails for it.
    private val claimToFinishMs = 2_000L

    private fun textOf(poll: JobPoll): String {
        if (poll !is JobPoll.Result) {
            throw AssertionError("whisper-server: expected a result but got ${poll::class.simpleName}")
        }
        return poll.text
    }

    private fun storedResults(temp: TempDatabase): Long =
        inTransaction(temp) { connection ->
            TestDatabases.longs(connection, "SELECT count(*) FROM jobs WHERE result IS NOT NULL").single()
        }

    /** Claims one job, moves the clock on, then completes it with [result]: the finish time is later than the claim time. */
    private fun finishedLaterThanClaimed(store: JobStore, result: String): Long {
        val claim = runBlocking { JobFixtures.claimed(store, 1L) }
        clock.advance(Duration.ofMillis(claimToFinishMs))
        runBlocking { store.complete(claim.job.id, result) }
        return claim.job.id
    }

    @Test
    fun `one millisecond before the configured window the fetch still returns the result`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, ttlMs = ttlMs)
        val id: Long = finishedLaterThanClaimed(store, "inside the configured window")
        clock.advance(Duration.ofMillis(ttlMs - 1L))

        val poll: JobPoll = runBlocking { store.fetch(id, 1L) }

        assertEquals(
            "whisper-server: the result must live until the configured TTL after it finished",
            "inside the configured window",
            textOf(poll),
        )
        assertEquals("whisper-server: a fetch inside the configured window must leave the stored result", 1L, storedResults(temp))
    }

    @Test
    fun `at exactly the configured window the fetch answers result gone and clears the stored text`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, ttlMs = ttlMs)
        val id: Long = finishedLaterThanClaimed(store, "too late for the configured window")
        assertEquals("whisper-server: the result must be stored before the fetch", 1L, storedResults(temp))
        clock.advance(Duration.ofMillis(ttlMs))

        val poll: JobPoll = runBlocking { store.fetch(id, 1L) }

        assertSame("whisper-server: at the configured TTL exactly the result must be gone", JobPoll.ResultGone, poll)
        assertEquals("whisper-server: the fetch at the configured TTL must clear the stored text", 0L, storedResults(temp))
    }
}
