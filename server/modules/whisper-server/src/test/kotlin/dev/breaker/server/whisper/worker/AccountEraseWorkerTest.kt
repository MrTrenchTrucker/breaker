package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.JobStoreOps
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val GONE: Long = 7L
private const val STAYS: Long = 8L
private val KEY: String = "Q".repeat(43) + "="

/** An erased job must never wait. */
private val NO_PAUSE = Pause { duration -> throw AssertionError("the worker paused for $duration") }

private val SEALER = ResultSealer { accountId, _, _ ->
    SealedCopy(UUID(accountId, accountId).toString(), accountId, "Zm9v".repeat(17))
}

/** The worker and the sealed forward when an account is erased under them. */
internal class AccountEraseWorkerTest : TempDatabaseTest() {

    private fun store(temp: TempDatabase): JobStore = JobFixtures.store(temp, MutableClock(JobFixtures.START))

    private suspend fun rows(temp: TempDatabase): List<String> = temp.db.transaction { connection ->
        TestDatabases.strings(connection, "SELECT owner_account_id || ' ' || status FROM jobs ORDER BY id")
    }

    /** A call to the service during which the account is erased; [then] is its answer. */
    private fun erasedDuring(store: JobStore, then: ForwardOutcome): ForwardStep = { _ ->
        store.eraseAccount(GONE, false)
        then
    }

    /**
     * One job of the erased account and one of another. The erased one must end with no pause, no log line, one
     * forward, nothing stored, and the next job must run at once.
     */
    private suspend fun endsQuietly(sealKey: String?, outcome: ForwardOutcome) {
        val temp = openTemp()
        val store = store(temp)
        val forwarder = ScriptedForwarder(listOf(erasedDuring(store, outcome)))
        var woken = 0
        val worker = QueueWorker(store, forwarder, NO_PAUSE, sealer = SEALER, onSealedCopyStored = { woken += 1 })
        store.enqueue(GONE, JobFixtures.audio(1), null, sealKey)
        val next = store.enqueue(STAYS, JobFixtures.audio(2))
        val lines = ArrayList<String>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                lines.add(record.message ?: "")
            }

            override fun flush() {}

            override fun close() {}
        }
        val logger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")
        logger.addHandler(handler)
        try {
            assertTrue("the erased job must count as handled", worker.runOnce())
            assertEquals("nothing of the erased job is stored", listOf("$STAYS queued"), rows(temp))
            assertEquals("no sealed copy", 0, SealedOutbox(temp.db).count())
            assertEquals("no wake for a copy that does not exist", 0, woken)
            assertTrue("the next job runs", worker.runOnce())
        } finally {
            logger.removeHandler(handler)
        }
        assertEquals("one call for each job", listOf(1L, next), forwarder.jobIds())
        assertEquals("the next job is done", listOf("$STAYS done"), rows(temp))
        assertEquals("an erased job writes no log line", emptyList<String>(), lines)
    }

    @Test
    fun `a result without a sealed copy is dropped`(): Unit = WorkerFixtures.runBounded {
        endsQuietly(null, ForwardOutcome.Success("late result"))
    }

    @Test
    fun `a result with a sealed copy is dropped and no copy is stored`(): Unit = WorkerFixtures.runBounded {
        endsQuietly(KEY, ForwardOutcome.Success("late result"))
    }

    @Test
    fun `a failed call of an erased job is not tried again and does not pause`(): Unit = WorkerFixtures.runBounded {
        endsQuietly(null, ForwardOutcome.Failure("busy"))
    }

    @Test
    fun `a last failure of an erased job stores no failed row`(): Unit = WorkerFixtures.runBounded {
        endsQuietly(null, ForwardOutcome.Failure("timeout", retryable = false))
    }

    @Test
    fun `a job erased before the seal target is read is never sent out`(): Unit = WorkerFixtures.runBounded {
        val temp = openTemp()
        val store = store(temp)
        val erasing = object : JobStoreOps by store {
            override suspend fun sealTarget(jobId: Long): String? {
                store.eraseAccount(GONE, false)
                return store.sealTarget(jobId)
            }
        }
        val forwarder = ScriptedForwarder()
        store.enqueue(GONE, JobFixtures.audio(1), null, KEY)

        assertTrue("the erased job must count as handled", QueueWorker(erasing, forwarder, NO_PAUSE).runOnce())

        assertEquals("the audio of an erased job must not be forwarded", 0, forwarder.calls.size)
        assertEquals("nothing is stored", emptyList<String>(), rows(temp))
    }

    @Test
    fun `a job erased during the pause ends at the next attempt`(): Unit = WorkerFixtures.runBounded {
        val temp = openTemp()
        val store = store(temp)
        var pauses = 0
        val erasingPause = Pause {
            pauses += 1
            store.eraseAccount(GONE, false)
        }
        val forwarder = ScriptedForwarder(fallback = WorkerFixtures.failure("busy"))
        store.enqueue(GONE, JobFixtures.audio(1))

        assertTrue("the erased job must count as handled", QueueWorker(store, forwarder, erasingPause).runOnce())

        assertEquals("only the pause under way", 1, pauses)
        assertEquals("no second call", 1, forwarder.calls.size)
        assertEquals("nothing is stored", emptyList<String>(), rows(temp))
    }

    /** Three sealed rows in one batch; the first hand-off erases the account and every call answers [answer]. */
    private suspend fun handOver(answer: HandOffAnswer): Pair<List<Long>, List<Long>> {
        val temp = openTemp()
        val store = store(temp)
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, GONE), 1L)
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(2L, GONE), 2L)
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(3L, STAYS), 3L)
        val sent = ArrayList<Long>()
        val handOff = SealedHandOff { copy ->
            store.eraseAccount(GONE, false)
            sent.add(copy.accountId)
            if (copy.accountId == STAYS) HandOffAnswer.DELIVERED else answer
        }
        val loop = SealedForwardLoop(SealedOutbox(temp.db), handOff, { 10L }, 1_000L, 1_000L, NO_PAUSE, {})
        loop.passOnce()
        return sent to SealedOutbox(temp.db).oldest(10).map { it.copy.accountId }
    }

    @Test
    fun `a sealed row handed over after the erase ends quietly and the pass goes on`(): Unit = WorkerFixtures.runBounded {
        val (sent, left) = handOver(HandOffAnswer.DELIVERED)
        assertEquals("the whole batch is handed over", listOf(GONE, GONE, STAYS), sent)
        assertEquals("no row is left", emptyList<Long>(), left)
    }

    @Test
    fun `a full answer for an erased row ends quietly and the pass goes on`(): Unit = WorkerFixtures.runBounded {
        val (sent, left) = handOver(HandOffAnswer.ACCOUNT_FULL)
        assertEquals("the other account is still served", listOf(GONE, STAYS), sent)
        assertEquals("no row is left", emptyList<Long>(), left)
    }
}
