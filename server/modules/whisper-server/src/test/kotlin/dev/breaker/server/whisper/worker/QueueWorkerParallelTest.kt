package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.ClaimedJob
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStoreOps
import dev.breaker.server.whisper.jobs.MutableClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A worker with more than one loop (BREAKER_WHISPER_WORKERS above 1) forwards up to that many jobs
 * at once, never two of one account, recovers interrupted jobs exactly once, and picks up a job a
 * finished one unblocks. Every wait is a signal: a gate per job, never a clock.
 */
internal class QueueWorkerParallelTest : TempDatabaseTest() {

    /** One entered-signal and one release-gate per job id. */
    private class Gates {
        private val entered = HashMap<Long, CompletableDeferred<Unit>>()
        private val release = HashMap<Long, CompletableDeferred<Unit>>()

        fun entered(id: Long): CompletableDeferred<Unit> = entered.getOrPut(id) { CompletableDeferred() }

        fun release(id: Long): CompletableDeferred<Unit> = release.getOrPut(id) { CompletableDeferred() }

        val step: ForwardStep = { request ->
            entered(request.jobId).complete(Unit)
            release(request.jobId).await()
            ForwardOutcome.Success(WorkerFixtures.resultFor(request.jobId))
        }
    }

    @Test
    fun `two loops forward two accounts at once and a finished job unblocks the waiting one`(): Unit = WorkerFixtures.runBounded {
        val gates = Gates()
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START), maxProcessing = 2)
        val forwarder = ScriptedForwarder(fallback = gates.step)
        val worker = QueueWorker(store, forwarder, RecordingPause(), workers = 2)
        val a = store.enqueue(1L, JobFixtures.audio(1))
        val b = store.enqueue(2L, JobFixtures.audio(2))
        val sameAsA = store.enqueue(1L, JobFixtures.audio(3))
        val d = store.enqueue(3L, JobFixtures.audio(4))

        val running = launch { worker.run() }
        gates.entered(a).await()
        gates.entered(b).await()
        assertEquals("whisper-server: the two oldest accounts' jobs run at once", listOf(a, b), forwarder.jobIds())

        gates.release(b).complete(Unit)
        gates.entered(d).await()
        assertEquals(
            "whisper-server: the freed loop skips account 1's waiting job and takes account 3's",
            listOf(a, b, d),
            forwarder.jobIds(),
        )

        gates.release(a).complete(Unit)
        gates.entered(sameAsA).await()
        running.cancel()
        running.join()

        assertEquals("whisper-server: never more than two forwards at once", 2, forwarder.maxInFlight)
        assertEquals("whisper-server: every job forwarded exactly once", listOf(a, b, d, sameAsA), forwarder.jobIds())
    }

    @Test
    fun `one wake while every loop is idle starts as many jobs as there is room for`(): Unit = WorkerFixtures.runBounded {
        val gates = Gates()
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START), maxProcessing = 2)
        val bothIdle = CompletableDeferred<Unit>()
        var emptyClaims = 0
        // Signals once both loops have found the queue empty; each loop goes straight on to its wait.
        val watched = object : JobStoreOps by store {
            override suspend fun claimNext(): ClaimedJob? {
                val claim = store.claimNext()
                if (claim == null) {
                    emptyClaims += 1
                    if (emptyClaims == 2) bothIdle.complete(Unit)
                }
                return claim
            }
        }
        val forwarder = ScriptedForwarder(fallback = gates.step)
        val worker = QueueWorker(watched, forwarder, RecordingPause(), workers = 2)

        val running = launch { worker.run() }
        bothIdle.await()
        val a = store.enqueue(1L, JobFixtures.audio(1))
        val b = store.enqueue(2L, JobFixtures.audio(2))
        worker.wake()

        gates.entered(a).await()
        gates.entered(b).await()
        assertEquals("whisper-server: one wake must reach both idle loops", listOf(a, b), forwarder.jobIds())
        running.cancel()
        running.join()
    }

    @Test
    fun `one loop keeps one forward at a time`(): Unit = WorkerFixtures.runBounded {
        val gates = Gates()
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START), maxProcessing = 1)
        val forwarder = ScriptedForwarder(fallback = gates.step)
        val worker = QueueWorker(store, forwarder, RecordingPause())
        val a = store.enqueue(1L, JobFixtures.audio(1))
        val b = store.enqueue(2L, JobFixtures.audio(2))

        val running = launch { worker.run() }
        gates.entered(a).await()
        gates.release(a).complete(Unit)
        gates.entered(b).await()
        gates.release(b).complete(Unit)
        running.cancel()
        running.join()

        assertEquals("whisper-server: one loop never overlaps two forwards", 1, forwarder.maxInFlight)
    }

    @Test
    fun `interrupted jobs are recovered once however many loops run`(): Unit = WorkerFixtures.runBounded {
        val allLoopsClaimed = CompletableDeferred<Unit>()
        var recoveries = 0
        var claims = 0
        val store = object : JobStoreOps {
            override suspend fun claimNext(): ClaimedJob? {
                claims += 1
                if (claims >= 3) allLoopsClaimed.complete(Unit)
                return null
            }
            override suspend fun beginRetryAttempt(jobId: Long): Int = error("not called")
            override suspend fun complete(jobId: Long, result: String) = error("not called")
            override suspend fun fail(jobId: Long, error: String) = error("not called")
            override suspend fun recoverInterrupted(): Int {
                recoveries += 1
                return 0
            }
        }
        val worker = QueueWorker(store, ScriptedForwarder(), RecordingPause(), workers = 3)

        val running = launch { worker.run() }
        allLoopsClaimed.await()
        running.cancel()
        running.join()

        assertEquals("whisper-server: recovery must run once, before any loop claims", 1, recoveries)
        assertTrue("whisper-server: each of the three loops must have tried a claim, claims: $claims", claims >= 3)
    }

    @Test
    fun `a worker count outside one to sixteen is refused`() {
        for (bad in listOf(0, 17)) {
            val refused = try {
                QueueWorker(JobFixtures.store(openTemp(), MutableClock(JobFixtures.START)), ScriptedForwarder(), workers = bad)
                false
            } catch (_: IllegalArgumentException) {
                true
            }
            assertTrue("whisper-server: a worker count of $bad must be refused", refused)
        }
    }
}
