package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class JobStoreCompleteSealedTest : TempDatabaseTest() {
    private val clock = MutableClock(JobFixtures.START)
    private val sealed68: String = "Zm9v".repeat(17)

    private fun forward(n: Long): String = UUID(n, n).toString()

    private fun copy(n: Long, sealed: String = sealed68): SealedCopy = SealedCopy(forward(n), 7L, sealed)

    private suspend fun resultOf(store: JobStore, id: Long): String? = (store.fetch(id, 1L) as? JobPoll.Result)?.text

    private suspend fun snapshot(temp: TempDatabase): List<String> = temp.db.transaction { connection -> JobFixtures.snapshot(connection) }

    private suspend fun outboxCount(temp: TempDatabase): Int = SealedOutbox(temp.db).count()

    @Test
    fun `completing with a copy finishes the job, returns the result and writes one outbox row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = JobFixtures.claimed(store).job.id
            val written = copy(1L)
            store.completeWithSealed(id, "the result text", written)

            assertEquals("whisper-server: the job must be done", JobStatus.DONE, store.get(id)!!.status)
            assertEquals("whisper-server: the result must be fetchable", "the result text", resultOf(store, id))
            val rows = SealedOutbox(temp.db).oldest(10)
            assertEquals("whisper-server: one outbox row", 1, rows.size)
            assertEquals("whisper-server: the outbox forward id", written.forwardId, rows[0].copy.forwardId)
            assertEquals("whisper-server: the outbox account id", 7L, rows[0].copy.accountId)
            assertEquals("whisper-server: the outbox sealed text", sealed68, rows[0].copy.sealedB64)
            assertEquals("whisper-server: the outbox creation time is the store clock", JobFixtures.START.toEpochMilli(), rows[0].createdAtMs)
            assertEquals("whisper-server: a new outbox row has no attempts", 0, rows[0].attempts)
        }
    }

    @Test
    fun `completing with no copy finishes the job as complete does and writes no outbox row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = JobFixtures.claimed(store).job.id

            store.completeWithSealed(id, "plain result", null)

            val job = store.get(id)!!
            assertEquals("whisper-server: the job must be done", JobStatus.DONE, job.status)
            assertEquals("whisper-server: the finish time is the store clock", JobFixtures.START, job.finishedAt)
            assertEquals("whisper-server: the result must be fetchable", "plain result", resultOf(store, id))
            assertEquals("whisper-server: no outbox row without a copy", 0, outboxCount(temp))
        }
    }

    @Test
    fun `a repeated forward id fails and leaves the job and the first outbox row as they were`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val first = JobFixtures.claimed(store).job.id
            store.completeWithSealed(first, "first result", copy(1L))
            val second = JobFixtures.claimed(store).job.id
            val before = snapshot(temp)

            TestDatabases.expectFailure<Exception>("a repeated forward id") { store.completeWithSealed(second, "second result", copy(1L, "YmFy".repeat(17))) }

            assertEquals("whisper-server: a failed completion must change no row", before, snapshot(temp))
            assertEquals("whisper-server: the second job stays processing", JobStatus.PROCESSING, store.get(second)!!.status)
            assertEquals("whisper-server: the second job keeps no result", listOf(1L), temp.db.transaction { connection ->
                TestDatabases.longs(connection, "SELECT count(*) FROM jobs WHERE id = $second AND result IS NULL")
            })
            val rows = SealedOutbox(temp.db).oldest(10)
            assertEquals("whisper-server: still one outbox row", 1, rows.size)
            assertEquals("whisper-server: the first outbox row keeps its sealed text", sealed68, rows[0].copy.sealedB64)
            assertEquals("whisper-server: the first outbox row keeps its forward id", forward(1L), rows[0].copy.forwardId)
        }
    }

    @Test
    fun `a job that is not processing is refused and writes no outbox row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val queued = store.enqueue(1L, JobFixtures.audio(2))

            val failure = TestDatabases.expectFailure<IllegalJobTransitionException>("a copy for a queued job") { store.completeWithSealed(queued, "late result", copy(1L)) }

            assertEquals("whisper-server: the refusal names the job and its status", "whisper-server: job $queued is not processing (status queued)", failure.message)
            assertEquals("whisper-server: the job stays queued", JobStatus.QUEUED, store.get(queued)!!.status)
            assertEquals("whisper-server: no outbox row for a refused completion", 0, outboxCount(temp))
        }
    }

    @Test
    fun `a blank result is refused and writes no outbox row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = JobFixtures.claimed(store).job.id
            for (blank in listOf("", "   ", "\n\t")) {
                val failure = TestDatabases.expectFailure<IllegalArgumentException>("a blank result") { store.completeWithSealed(id, blank, copy(1L)) }
                assertEquals("whisper-server: the refusal message", "whisper-server: the result is blank", failure.message)
            }

            assertEquals("whisper-server: no outbox row for a refused completion", 0, outboxCount(temp))
            assertEquals("whisper-server: the job stays processing", JobStatus.PROCESSING, store.get(id)!!.status)
        }
    }

    @Test
    fun `the outbox row survives the purge of its finished job`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = JobFixtures.claimed(store).job.id
            store.completeWithSealed(id, "kept result", copy(1L))
            clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))

            assertEquals("whisper-server: the purge must delete the finished job", 1, store.purgeFinished())

            assertNull("whisper-server: the done job row must be gone", store.get(id))
            assertEquals("whisper-server: the outbox row must survive the purge", 1, outboxCount(temp))
        }
    }

    @Test
    fun `plain complete still writes no outbox row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = JobFixtures.claimed(store).job.id

            store.complete(id, "plain result")

            assertEquals("whisper-server: the job must be done", JobStatus.DONE, store.get(id)!!.status)
            assertEquals("whisper-server: plain complete writes no outbox row", 0, outboxCount(temp))
        }
    }
}
