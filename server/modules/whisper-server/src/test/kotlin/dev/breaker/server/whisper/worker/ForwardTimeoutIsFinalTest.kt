package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import java.io.IOException
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The real forwarder and the real worker against a speech service on loopback that can hold its answer.
 * A service that did not answer in time is busy with the job, so a second call would only wait behind
 * the first one: the job ends with that attempt. Any other failure keeps its four attempts.
 */
internal class ForwardTimeoutIsFinalTest : TempDatabaseTest() {

    /** What the fake does with one request; a request after the last scripted one gets [TEXT]. */
    private enum class Answer { TEXT, LATE_TEXT, ERROR, HELD }

    private lateinit var server: HttpServer
    private lateinit var handlers: ExecutorService
    private val script = ConcurrentLinkedQueue<Answer>()
    private val requests = AtomicInteger(0)
    private val testEnded = CountDownLatch(1)

    @Before
    fun startFake() {
        // One thread for each request a job can make and one more, so a held answer never blocks another request.
        handlers = Executors.newFixedThreadPool(5)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = handlers
        server.createContext("/v1/audio/transcriptions") { exchange -> answer(exchange) }
        server.start()
        // The first call of a process loads classes; that time must not count against the short timeout below.
        WorkerFixtures.runBounded {
            forwarder(PATIENT).forward(ForwardRequest(0L, JobFixtures.audio(9), 1))
        }
        assertEquals("whisper-server: the fake must have seen the first call", 1, requests.getAndSet(0))
    }

    @After
    fun stopFake() {
        testEnded.countDown()
        server.stop(0)
        handlers.shutdownNow()
        assertTrue("whisper-server: the threads of the fake must end", handlers.awaitTermination(10, TimeUnit.SECONDS))
    }

    private fun answer(exchange: HttpExchange) {
        requests.incrementAndGet()
        val step = script.poll() ?: Answer.TEXT
        try {
            exchange.requestBody.readBytes()
            when (step) {
                Answer.HELD -> testEnded.await(30, TimeUnit.SECONDS)
                Answer.LATE_TEXT -> testEnded.await(LATE_MS, TimeUnit.MILLISECONDS)
                else -> Unit
            }
            val bytes = "{\"text\":\"hello\"}".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (step == Answer.ERROR) 500 else 200, bytes.size.toLong())
            exchange.responseBody.use { body -> body.write(bytes) }
        } catch (gone: IOException) {
            // The caller has given up on this request and closed the connection.
        } catch (stopped: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            exchange.close()
        }
    }

    private fun forwarder(requestTimeout: Duration): HttpTranscriptionForwarder = HttpTranscriptionForwarder(
        DownstreamConfig(baseUrl = "http://127.0.0.1:${server.address.port}", requestTimeout = requestTimeout),
    )

    private class Rig(val temp: TempDatabase, val store: JobStore, val pause: RecordingPause, val worker: QueueWorker)

    /** One worker; a call that [isShort] accepts has the short timeout, every other call has a long one. */
    private fun rigWith(isShort: (ForwardRequest) -> Boolean): Rig {
        val short = forwarder(SHORT)
        val patient = forwarder(PATIENT)
        val byRequest = TranscriptionForwarder { request ->
            if (isShort(request)) short.forward(request) else patient.forward(request)
        }
        val temp = openTemp()
        val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val pause = RecordingPause()
        return Rig(temp, store, pause, QueueWorker(store, byRequest, pause))
    }

    @Test
    fun `a job whose call timed out is failed after one request and the next job is carried`(): Unit =
        WorkerFixtures.runBounded {
            script.add(Answer.HELD)
            val rig = rigWith { request -> request.jobId == 1L }
            WorkerFixtures.enqueueJobs(rig.store, 2)

            assertTrue("whisper-server: runOnce must report that it handled job 1", rig.worker.runOnce())

            assertEquals("whisper-server: exactly one request may reach the speech service", 1, requests.get())
            assertEquals("whisper-server: no pause may follow a timeout", emptyList<Duration>(), rig.pause.durations)
            val timedOut = WorkerFixtures.rawJob(rig.temp.db, 1L)
            assertEquals("whisper-server: the job must end failed", "failed", timedOut.status)
            assertEquals("whisper-server: one attempt must be counted", 1L, timedOut.attempts)
            assertEquals(
                "whisper-server: the stored error must name the one attempt and the timeout",
                "failed after 1 attempt: whisper-server: the transcription service timed out",
                timedOut.error,
            )
            assertEquals("whisper-server: a failed job has no audio", false, timedOut.hasAudio)

            assertTrue("whisper-server: runOnce must report that it handled job 2", rig.worker.runOnce())

            assertEquals("whisper-server: job 2 must have its own request", 2, requests.get())
            assertEquals("whisper-server: job 2 must be done", "done", WorkerFixtures.rawJob(rig.temp.db, 2L).status)
        }

    @Test
    fun `a job whose every call is answered with a 500 is asked four times`(): Unit = WorkerFixtures.runBounded {
        repeat(4) { script.add(Answer.ERROR) }
        val rig = rigWith { false }
        rig.store.enqueue(1L, JobFixtures.audio(1))

        assertTrue("whisper-server: runOnce must report that it handled the job", rig.worker.runOnce())

        assertEquals("whisper-server: four requests must reach the speech service", 4, requests.get())
        assertEquals("whisper-server: three pauses between four attempts", 3, rig.pause.durations.size)
        assertEquals(
            "whisper-server: the stored error must name the four attempts and the status",
            "failed after 4 attempts: whisper-server: the transcription service returned HTTP 500",
            WorkerFixtures.rawJob(rig.temp.db, 1L).error,
        )
    }

    @Test
    fun `a timeout at the second attempt ends the job there`(): Unit = WorkerFixtures.runBounded {
        script.add(Answer.ERROR)
        script.add(Answer.HELD)
        val rig = rigWith { request -> request.attempt == 2 }
        rig.store.enqueue(1L, JobFixtures.audio(1))

        assertTrue("whisper-server: runOnce must report that it handled the job", rig.worker.runOnce())

        assertEquals("whisper-server: two requests must reach the speech service", 2, requests.get())
        assertEquals("whisper-server: one pause, after the 500", listOf(Duration.ofSeconds(10)), rig.pause.durations)
        val row = WorkerFixtures.rawJob(rig.temp.db, 1L)
        assertEquals("whisper-server: the job must end failed", "failed", row.status)
        assertEquals("whisper-server: two attempts must be counted", 2L, row.attempts)
        assertEquals(
            "whisper-server: the stored error must name the two attempts and the timeout",
            "failed after 2 attempts: whisper-server: the transcription service timed out",
            row.error,
        )
    }

    @Test
    fun `an answer that comes late but inside the timeout finishes the job with one request`(): Unit =
        WorkerFixtures.runBounded {
            script.add(Answer.LATE_TEXT)
            val rig = rigWith { false }
            rig.store.enqueue(1L, JobFixtures.audio(1))

            assertTrue("whisper-server: runOnce must report that it handled the job", rig.worker.runOnce())

            assertEquals("whisper-server: one request must be enough", 1, requests.get())
            val row = WorkerFixtures.rawJob(rig.temp.db, 1L)
            assertEquals("whisper-server: the job must end done", "done", row.status)
            assertNull("whisper-server: a done job has no error", row.error)
        }

    private companion object {
        // Long enough for a busy machine to connect and to hand the request to the fake before it ends.
        val SHORT: Duration = Duration.ofSeconds(2)
        val PATIENT: Duration = Duration.ofSeconds(20)

        // Longer than the short timeout, so only the longer one lets this answer through.
        const val LATE_MS: Long = 2_500L
    }
}
