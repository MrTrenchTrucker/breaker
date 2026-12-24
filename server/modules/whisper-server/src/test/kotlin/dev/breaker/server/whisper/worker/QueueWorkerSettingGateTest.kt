package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.ClaimedJob
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.JobStoreOps
import dev.breaker.server.whisper.jobs.MutableClock
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The setting is asked before the claim: a job waits untouched while no service may be used. */
internal class QueueWorkerSettingGateTest : TempDatabaseTest() {

    private class ClaimCountingStore(private val inner: JobStore) : JobStoreOps by inner {
        var claims = 0
            private set

        override suspend fun claimNext(): ClaimedJob? {
            claims += 1
            return inner.claimNext()
        }
    }

    private val serviceA = DownstreamConfig(baseUrl = "http://a.example", apiKey = "key-of-a", checked = true)
    private val serviceB = DownstreamConfig(baseUrl = "http://b.example", checked = true)

    @Test
    fun `while switched off or unknown nothing is claimed and the job keeps its attempts and its audio`(): Unit =
        WorkerFixtures.runBounded {
            for (waiting in listOf(ServiceAnswer.SwitchedOff, ServiceAnswer.Unknown)) {
                val temp = openTemp()
                val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
                val counted = ClaimCountingStore(store)
                val forwarder = ScriptedForwarder()
                val pause = RecordingPause()
                val worker = QueueWorker(counted, forwarder, pause, setting = { waiting })
                store.enqueue(1L, JobFixtures.audio(1))

                repeat(2) { assertTrue("whisper-server: the loop must ask again", worker.runOnce()) }

                assertEquals("whisper-server: the store must not be asked for a job", 0, counted.claims)
                assertEquals(
                    "whisper-server: ten seconds before each new look",
                    listOf(Duration.ofSeconds(10), Duration.ofSeconds(10)),
                    pause.durations,
                )
                assertEquals("whisper-server: nothing is forwarded", 0, forwarder.calls.size)
                val row = WorkerFixtures.rawJob(temp.db, 1L)
                assertEquals("whisper-server: the job stays queued", "queued", row.status)
                assertEquals("whisper-server: no attempt is counted", 0L, row.attempts)
                assertTrue("whisper-server: the audio is kept", row.hasAudio)
                assertNull("whisper-server: waiting is no error", row.error)
            }
        }

    @Test
    fun `a waiting job runs when the setting comes and nobody wakes the worker`(): Unit = WorkerFixtures.runBounded {
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))
        val answers = ArrayDeque(listOf(ServiceAnswer.Unknown, ServiceAnswer.SwitchedOff))
        val seen = CompletableDeferred<DownstreamConfig?>()
        val forwarder = TranscriptionForwarder { request ->
            seen.complete(request.target)
            ForwardOutcome.Success("result")
        }
        val id = store.enqueue(1L, JobFixtures.audio(1))
        val worker = QueueWorker(
            store, forwarder, RecordingPause(), setting = { answers.removeFirstOrNull() ?: ServiceAnswer.Use(serviceA) },
        )

        val running = launch { worker.run() }
        try {
            assertEquals("whisper-server: job $id must go to the service of the setting", serviceA, seen.await())
        } finally {
            running.cancelAndJoin()
        }
    }

    @Test
    fun `a job in its retries stays with its first service and the next job takes the new one`(): Unit =
        WorkerFixtures.runBounded {
            val temp = openTemp()
            val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
            var inUse: ServiceAnswer = ServiceAnswer.Use(serviceA)
            var asked = 0
            val targets = ArrayList<Pair<Long, DownstreamConfig?>>()
            val forwarder = TranscriptionForwarder { request ->
                targets.add(Pair(request.jobId, request.target))
                inUse = ServiceAnswer.Use(serviceB)
                if (request.jobId == 1L && request.attempt < 4) ForwardOutcome.Failure("no") else ForwardOutcome.Success("result")
            }
            val worker = QueueWorker(
                store, forwarder, RecordingPause(),
                setting = {
                    asked += 1
                    inUse
                },
            )
            WorkerFixtures.enqueueJobs(store, 2)

            assertTrue(worker.runOnce())
            assertEquals("whisper-server: the setting is asked once for a job", 1, asked)
            assertTrue(worker.runOnce())

            assertEquals(
                "whisper-server: four tries at the first service, then the next job at the new one",
                listOf(Pair(1L, serviceA), Pair(1L, serviceA), Pair(1L, serviceA), Pair(1L, serviceA), Pair(2L, serviceB)),
                targets,
            )
            assertEquals("done", WorkerFixtures.rawJob(temp.db, 1L).status)
        }

    @Test
    fun `an empty queue is reported as empty when a service is in use`(): Unit = WorkerFixtures.runBounded {
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))
        val pause = RecordingPause()
        val worker = QueueWorker(store, ScriptedForwarder(), pause, setting = { ServiceAnswer.Use(serviceA) })

        assertFalse("whisper-server: the queue is empty", worker.runOnce())
        assertEquals("whisper-server: an empty queue waits for a wake-up, not for a pause", 0, pause.durations.size)
    }

    @Test
    fun `a worker without a setting names no service`(): Unit = WorkerFixtures.runBounded {
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))
        val targets = ArrayList<DownstreamConfig?>()
        val forwarder = TranscriptionForwarder { request ->
            targets.add(request.target)
            ForwardOutcome.Success("result")
        }
        store.enqueue(1L, JobFixtures.audio(1))

        assertTrue(QueueWorker(store, forwarder, RecordingPause()).runOnce())

        assertEquals(listOf<DownstreamConfig?>(null), targets)
    }
}
