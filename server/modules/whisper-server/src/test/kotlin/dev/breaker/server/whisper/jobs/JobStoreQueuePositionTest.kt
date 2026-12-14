package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabaseTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A queued job's poll carries its place in the queue: 1 + the number of queued jobs (of any
 * account) created before it. Every other state carries none.
 */
internal class JobStoreQueuePositionTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)

    private fun position(store: JobStore, id: Long, owner: Long): Int? {
        val poll = runBlocking { store.fetch(id, owner) }
        if (poll !is JobPoll.Pending) throw AssertionError("whisper-server: expected a pending poll for $id but got $poll")
        return poll.position
    }

    @Test
    fun `queued jobs count the queued jobs of every account before them`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val a = runBlocking { store.enqueue(1L, JobFixtures.audio(1)) }
        val b = runBlocking { store.enqueue(2L, JobFixtures.audio(2)) }
        val c = runBlocking { store.enqueue(1L, JobFixtures.audio(3)) }

        assertEquals("whisper-server: the oldest queued job is next", 1, position(store, a, 1L))
        assertEquals("whisper-server: another account's job counts", 2, position(store, b, 2L))
        assertEquals("whisper-server: the third queued job", 3, position(store, c, 1L))
    }

    @Test
    fun `a claimed job no longer counts and carries no position itself`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val a = runBlocking { store.enqueue(1L, JobFixtures.audio(1)) }
        val b = runBlocking { store.enqueue(2L, JobFixtures.audio(2)) }

        runBlocking { store.claimNext() }

        assertNull("whisper-server: a processing job carries no position", position(store, a, 1L))
        assertEquals("whisper-server: the job behind it moves up", 1, position(store, b, 2L))
    }

    @Test
    fun `a room above one carries no position`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, JobPolicy.RESULT_WINDOW_MS, 2)
        val a = runBlocking { store.enqueue(1L, JobFixtures.audio(1)) }
        val b = runBlocking { store.enqueue(2L, JobFixtures.audio(2)) }

        assertNull("whisper-server: room above one — no position on first", position(store, a, 1L))
        assertNull("whisper-server: room above one — no position on second", position(store, b, 2L))
    }

    @Test
    fun `queue position capped at 1000 ahead`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, JobPolicy.RESULT_WINDOW_MS, 1)
        val first = runBlocking { store.enqueue(1L, JobFixtures.audio(1)) }
        for (i in 2..1000) {
            runBlocking { store.enqueue(2L, JobFixtures.audio(i)) }
        }
        val last = runBlocking { store.enqueue(1L, JobFixtures.audio(1001)) }

        assertEquals("whisper-server: 1000 ahead still shows position", 1001, position(store, last, 1L))
        val oneMore = runBlocking { store.enqueue(2L, JobFixtures.audio(1002)) }
        assertNull("whisper-server: 1001 ahead — position omitted", position(store, oneMore, 2L))
    }

    @Test
    fun `finished jobs never count`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking { JobFixtures.doneJob(store, 1L) }
        runBlocking { JobFixtures.failedJob(store, 1L) }
        val queued = runBlocking { store.enqueue(2L, JobFixtures.audio(9)) }

        assertEquals("whisper-server: done and failed jobs are not ahead", 1, position(store, queued, 2L))
    }
}