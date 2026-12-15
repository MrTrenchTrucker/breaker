package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStoreOps
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The worker logs the store's sealed-copy cap refusals after a job landed: one line of fixed text
 * and the count (ADR-060), and nothing at all when no copy was refused. The count is scripted on a
 * fake store seam, so the line is tested without filling an outbox.
 */
internal class QueueWorkerCapLogTest : TempDatabaseTest() {

    /** A store seam whose drained refusal count the test scripts. */
    private class ScriptedRefusalsStore(private val delegate: JobStoreOps) : JobStoreOps by delegate {
        var refusals: Long = 0L

        override suspend fun takeSealedCapRefusals(): Long {
            val drained = refusals
            refusals = 0L
            return drained
        }
    }

    /** Collects every record the worker publishes on its logger. */
    private class CapturingHandler : Handler() {
        val records = ArrayList<LogRecord>()

        init {
            level = Level.ALL
        }

        override fun publish(record: LogRecord) {
            records.add(record)
        }

        override fun flush() {}

        override fun close() {}
    }

    @Test
    fun `a drained refusal count logs one fixed line carrying the count only`() = WorkerFixtures.runBounded {
        val rig = WorkerFixtures.rig(openTemp(), fallback = WorkerFixtures.success(JobFixtures.MARKER_RESULT))
        val store = ScriptedRefusalsStore(rig.store)
        store.refusals = 3L
        rig.store.enqueue(1L, JobFixtures.MARKER_AUDIO)
        val worker = QueueWorker(store, rig.forwarder, rig.pause)

        val logger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")
        val handler = CapturingHandler()
        val savedLevel = logger.level
        val savedParentHandlers = logger.useParentHandlers
        try {
            logger.addHandler(handler)
            logger.level = Level.ALL
            logger.useParentHandlers = false
            try {
                worker.runOnce()
            } catch (_: Exception) {
                // A failure of the worker itself must surface as a missing log line below,
                // not as a throw from the capture.
            }
        } finally {
            logger.removeHandler(handler)
            logger.level = savedLevel
            logger.useParentHandlers = savedParentHandlers
        }

        val logText = handler.records.joinToString("\n") { record -> record.message ?: "" }
        assertEquals(
            "whisper-server: exactly one line may be logged for three refusals: $logText",
            1,
            handler.records.size,
        )
        assertTrue(
            "whisper-server: the line must carry the fixed text and the count: $logText",
            logText.contains("sealed copy refused by the outbox row cap: 3"),
        )
    }

    @Test
    fun `nothing is logged when no copy was refused`() = WorkerFixtures.runBounded {
        val rig = WorkerFixtures.rig(openTemp(), fallback = WorkerFixtures.success(JobFixtures.MARKER_RESULT))
        val store = ScriptedRefusalsStore(rig.store)
        rig.store.enqueue(1L, JobFixtures.MARKER_AUDIO)
        val worker = QueueWorker(store, rig.forwarder, rig.pause)

        val logger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")
        val handler = CapturingHandler()
        val savedLevel = logger.level
        val savedParentHandlers = logger.useParentHandlers
        try {
            logger.addHandler(handler)
            logger.level = Level.ALL
            logger.useParentHandlers = false
            try {
                worker.runOnce()
            } catch (_: Exception) {
                // A failure of the worker itself must surface as a non-empty capture below.
            }
        } finally {
            logger.removeHandler(handler)
            logger.level = savedLevel
            logger.useParentHandlers = savedParentHandlers
        }

        assertTrue(
            "whisper-server: the line must stay quiet when nothing was refused: ${handler.records.size}",
            handler.records.isEmpty(),
        )
    }
}
