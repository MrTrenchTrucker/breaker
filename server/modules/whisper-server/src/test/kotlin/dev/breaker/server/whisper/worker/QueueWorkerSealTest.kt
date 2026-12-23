package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.JobStoreOps
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ACCOUNT: Long = 7L
private const val RESULT: String = "sealed-result-text"
private const val BODY: String = "{\"v\":1,\"text\":\"sealed-result-text\",\"source\":\"server\",\"model\":\"server\",\"duration_ms\":0," +
    "\"created_at\":\"2027-01-15T08:00:00.000Z\"}"
private const val SECRET: String = "SEALER-SECRET-MARKER"
private val SEAL_KEY: String = "Q".repeat(43) + "="
private val FORWARD_ID: String = UUID(7L, 7L).toString()
private val SEALED_TEXT: String = "Zm9v".repeat(17)

private fun copyFor(accountId: Long): SealedCopy = SealedCopy(FORWARD_ID, accountId, SEALED_TEXT)

private data class SealCall(val accountId: Long, val keyText: String, val result: String)

/** A sealer that records each call and answers with [answer]. */
private class FakeSealer(private val answer: (Long) -> SealedCopy?) : ResultSealer {
    val calls = ArrayList<SealCall>()

    override fun sealFor(accountId: Long, keyText: String, result: String): SealedCopy? {
        calls.add(SealCall(accountId, keyText, result))
        return answer(accountId)
    }
}

/** A store that counts the seal target reads and the two write seams, and fails the reads on request. */
private class CountingStore(
    private val delegate: JobStore,
    private val forwarder: ScriptedForwarder,
    private val sealOutage: Boolean = false,
) : JobStoreOps by delegate {
    var sealReads = 0
    var callsAtSealRead = -1
    var completes = 0
    var sealedWrites = 0

    override suspend fun sealTarget(jobId: Long): String? {
        sealReads += 1
        if (callsAtSealRead < 0) callsAtSealRead = forwarder.calls.size
        if (sealOutage) throw StoreAccessException("sealTarget")
        return delegate.sealTarget(jobId)
    }

    override suspend fun complete(jobId: Long, result: String) {
        completes += 1
        delegate.complete(jobId, result)
    }

    override suspend fun completeWithSealed(jobId: Long, result: String, copy: SealedCopy?) {
        sealedWrites += 1
        delegate.completeWithSealed(jobId, result, copy)
    }
}

/** Collects the message of every record the worker logs on its logger. */
private class LogLines : Handler() {
    val lines = ArrayList<String>()

    init {
        level = Level.ALL
    }

    override fun publish(record: LogRecord) {
        lines.add(record.message ?: "")
    }

    override fun flush() {}

    override fun close() {}
}

/** Runs [block] with the worker logger captured, and returns the messages it logged. */
private fun withWorkerLog(block: () -> Unit): List<String> {
    val logger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")
    val handler = LogLines()
    val savedLevel = logger.level
    val savedParentHandlers = logger.useParentHandlers
    logger.addHandler(handler)
    logger.level = Level.ALL
    logger.useParentHandlers = false
    try {
        block()
    } finally {
        logger.removeHandler(handler)
        logger.level = savedLevel
        logger.useParentHandlers = savedParentHandlers
    }
    return handler.lines
}

/** The worker's seal step, end to end over a real store: a copy, a missing copy, and each way the sealer can fail. */
internal class QueueWorkerSealTest : TempDatabaseTest() {

    @Test
    fun `a job with a seal target that succeeds ends done with its result and one outbox row from the sealer`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
        val sealer = FakeSealer { accountId -> copyFor(accountId) }
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = sealer)
        val id = store.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        assertEquals("whisper-server: the job must end done", "done", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: the job must keep its result", RESULT, WorkerFixtures.rawJob(temp.db, id).result)
        val rows = SealedOutbox(temp.db).oldest(10)
        assertEquals("whisper-server: exactly one outbox row", 1, rows.size)
        assertEquals("whisper-server: the outbox forward id is the sealer's", FORWARD_ID, rows[0].copy.forwardId)
        assertEquals("whisper-server: the outbox account id is the job owner", ACCOUNT, rows[0].copy.accountId)
        assertEquals("whisper-server: the outbox text is the sealer's", SEALED_TEXT, rows[0].copy.sealedB64)
        assertEquals(
            "whisper-server: the sealer is called once with the owner, the key and the body of the copy",
            listOf(SealCall(ACCOUNT, SEAL_KEY, BODY)),
            sealer.calls,
        )
    }

    @Test
    fun `a job with no seal target ends done through complete, writes no outbox row and never calls the sealer`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val base = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
        val store = CountingStore(base, forwarder)
        val sealer = FakeSealer { accountId -> copyFor(accountId) }
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = sealer)
        val id = base.enqueue(ACCOUNT, JobFixtures.audio(1))

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        assertEquals("whisper-server: the job must end done", "done", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: no outbox row without a seal target", 0, SealedOutbox(temp.db).count())
        assertEquals("whisper-server: the sealer must not be called", emptyList<SealCall>(), sealer.calls)
        assertEquals("whisper-server: the job must finish through complete", 1, store.completes)
        assertEquals("whisper-server: completeWithSealed must not be used without a copy", 0, store.sealedWrites)
    }

    @Test
    fun `a sealer that returns null leaves the job done with no copy and the worker logs nothing extra`() {
        var outbox = -1
        var status = ""
        val lines = withWorkerLog {
            WorkerFixtures.runBounded {
                val temp = openTemp()
                val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
                val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
                val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = FakeSealer { null })
                val id = store.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)
                assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())
                status = WorkerFixtures.rawJob(temp.db, id).status
                outbox = SealedOutbox(temp.db).count()
            }
        }
        assertEquals("whisper-server: the job must end done", "done", status)
        assertEquals("whisper-server: no outbox row when the sealer returns null", 0, outbox)
        assertEquals("whisper-server: the worker must log nothing extra", emptyList<String>(), lines)
    }

    @Test
    fun `a sealer that throws a plain exception leaves the job done with no copy and one line that names only the class`() {
        var outbox = -1
        var status = ""
        val lines = withWorkerLog {
            WorkerFixtures.runBounded {
                val temp = openTemp()
                val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
                val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
                val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = FakeSealer { throw IllegalStateException(SECRET) })
                val id = store.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)
                assertTrue("whisper-server: the worker must go on after a sealer failure", worker.runOnce())
                status = WorkerFixtures.rawJob(temp.db, id).status
                outbox = SealedOutbox(temp.db).count()
            }
        }
        assertEquals("whisper-server: the job must end done", "done", status)
        assertEquals("whisper-server: no outbox row after a sealer failure", 0, outbox)
        assertEquals(
            "whisper-server: one worker line with the class name only",
            listOf("sealed copy failed (IllegalStateException)"),
            lines,
        )
        assertTrue("whisper-server: the exception message must never be logged: $lines", lines.none { line -> line.contains(SECRET) })
    }

    @Test
    fun `a cancellation thrown by the sealer reaches the caller, leaves the job processing and writes no outbox row`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val store = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = FakeSealer { throw CancellationException("SEALER-CANCEL") })
        val id = store.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)

        var cancelled = false
        try {
            worker.runOnce()
        } catch (caught: CancellationException) {
            cancelled = true
        }

        assertTrue("whisper-server: a cancellation from the sealer must reach the caller", cancelled)
        assertEquals("whisper-server: the job must stay processing", "processing", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: no outbox row for a cancelled seal", 0, SealedOutbox(temp.db).count())
    }

    @Test
    fun `a copy write that fails once is retried with the same forward id and leaves exactly one outbox row`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val base = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val flaky = FlakyJobStore(base).apply { completeThrows = 1 }
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
        val sealer = FakeSealer { accountId -> copyFor(accountId) }
        val pause = RecordingPause()
        val worker = QueueWorker(flaky, forwarder, pause, sealer = sealer)
        val id = base.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        assertEquals("whisper-server: the job must end done", "done", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: the sealer runs once, before the write is retried", 1, sealer.calls.size)
        assertEquals("whisper-server: one pause for the failed write", 1, pause.durations.size)
        assertEquals("whisper-server: the job is forwarded once", 1, forwarder.calls.size)
        val rows = SealedOutbox(temp.db).oldest(10)
        assertEquals("whisper-server: exactly one outbox row after the retry", 1, rows.size)
        assertEquals("whisper-server: the retried write keeps the same forward id", FORWARD_ID, rows[0].copy.forwardId)
    }

    @Test
    fun `the seal target is read once per job, not once per forward attempt, and before the first forward`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val base = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        // Two forward attempts: the first fails, the second succeeds. A per-attempt read would show as two.
        val forwarder = ScriptedForwarder(
            script = listOf(WorkerFixtures.failure("first attempt failed")),
            fallback = WorkerFixtures.success(RESULT),
        )
        val store = CountingStore(base, forwarder)
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = FakeSealer { accountId -> copyFor(accountId) })
        val id = base.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        assertEquals("whisper-server: the job must end done after the second attempt", "done", WorkerFixtures.rawJob(temp.db, id).status)
        assertEquals("whisper-server: the job must have been forwarded twice", 2, forwarder.calls.size)
        assertEquals("whisper-server: the seal target is read once for the job, not once per attempt", 1, store.sealReads)
        assertEquals("whisper-server: the seal target is read before the first forward", 0, store.callsAtSealRead)
    }

    @Test
    fun `a store outage on the seal target read fails the job before any forward call`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val base = JobFixtures.store(temp, MutableClock(JobFixtures.START))
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.success(RESULT))
        val store = CountingStore(base, forwarder, sealOutage = true)
        val sealer = FakeSealer { accountId -> copyFor(accountId) }
        val worker = QueueWorker(store, forwarder, RecordingPause(), sealer = sealer)
        val id = base.enqueue(ACCOUNT, JobFixtures.audio(1), null, SEAL_KEY)

        assertTrue("whisper-server: runOnce must report that it handled the job", worker.runOnce())

        val row = WorkerFixtures.rawJob(temp.db, id)
        assertEquals("whisper-server: the job must end failed", "failed", row.status)
        assertEquals("whisper-server: the failure names the exhausted store call", "store call failed after 10 attempts", row.error)
        assertEquals("whisper-server: no forward may run before the seal target is read", 0, forwarder.calls.size)
        assertEquals("whisper-server: the sealer must not run", 0, sealer.calls.size)
    }
}
