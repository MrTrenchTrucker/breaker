package dev.breaker.server.training.worker

import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.server.training.store.ClaimedJob
import dev.breaker.server.training.store.StoredSample
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.store.ModelLookup
import dev.breaker.server.training.store.PutSample
import dev.breaker.server.training.trainer.Trainer
import dev.breaker.server.training.trainer.TrainerOutcome
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState
import dev.breaker.shared.api.TrainingKind
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingWorkerTest {
    private val pair: Pair<TrainingStore, TrainingDatabase> = Fixtures.store()
    private val store: TrainingStore = pair.first
    private val work: File = Files.createTempDirectory("training-work").toFile()
    private val alice = 11L

    @After
    fun close() {
        pair.second.close()
        work.deleteRecursively()
    }

    /** A trainer that records what it was given and writes [archive]. */
    private class RecordingTrainer(
        private val archive: ByteArray? = Fixtures.archive(),
        private val gate: CompletableDeferred<Unit>? = null,
        val started: CompletableDeferred<Unit> = CompletableDeferred(),
    ) : Trainer {
        var wake = 0
        var send = 0
        var inputSeen: File? = null

        override suspend fun train(input: File, output: File): TrainerOutcome {
            inputSeen = input
            wake = File(input, "wake").listFiles()!!.size
            send = File(input, "send").listFiles()!!.size
            started.complete(Unit)
            gate?.await()
            if (archive == null) return TrainerOutcome.FAILED
            output.writeBytes(archive)
            return TrainerOutcome.WROTE_ARCHIVE
        }
    }

    private fun fill(wake: Int, send: Int, bad: Int = 0) = runBlocking {
        for (i in 1..wake) assertTrue(store.putSample(alice, TrainingKind.WAKE, "w$i", Fixtures.wav()) is PutSample.Stored)
        for (i in 1..send) store.putSample(alice, TrainingKind.SEND, "s$i", Fixtures.wav())
        for (i in 1..bad) store.putSample(alice, TrainingKind.SEND, "bad$i", Fixtures.wav(rate = 8000))
    }

    @Test
    fun enough_samples_train_and_store_the_checked_model_with_its_sha256() = runBlocking {
        fill(12, 10)
        val trainer = RecordingTrainer()
        val job = store.startJob(alice).status.jobId
        TrainingWorker(store, trainer, work).drain()
        assertEquals(TrainingJobState.DONE, store.jobStatus(alice, job)!!.state)
        assertEquals("every usable clip reaches the trainer", 12, trainer.wake)
        assertEquals(10, trainer.send)
        val model = store.model(alice, job) as ModelLookup.Found
        assertArrayEquals(Fixtures.archive(), model.bytes)
        assertEquals(sha256Hex(Fixtures.archive()), model.sha256)
        assertEquals(22, model.samplesUsed)
        assertFalse("the job's folder with the samples must be deleted", trainer.inputSeen!!.parentFile.exists())
    }

    @Test
    fun a_clip_in_another_format_is_skipped_and_counts_toward_too_few_samples() = runBlocking {
        fill(10, 9, bad = 5)
        val trainer = RecordingTrainer()
        val job = store.startJob(alice).status.jobId
        TrainingWorker(store, trainer, work).drain()
        val status = store.jobStatus(alice, job)!!
        assertEquals("nine usable send clips are too few", TrainingJobFailure.TOO_FEW_SAMPLES, status.failure)
        assertEquals("the trainer must not run", null, trainer.inputSeen)
    }

    @Test
    fun a_failed_trainer_or_a_refused_archive_ends_as_training_error() = runBlocking {
        fill(10, 10)
        val first = store.startJob(alice).status.jobId
        TrainingWorker(store, RecordingTrainer(archive = null), work).drain()
        assertEquals(TrainingJobFailure.TRAINING_ERROR, store.jobStatus(alice, first)!!.failure)

        val second = store.startJob(alice).status.jobId
        TrainingWorker(store, RecordingTrainer(archive = "not a model".toByteArray()), work).drain()
        assertEquals("an archive the phone would refuse must not be published", TrainingJobFailure.TRAINING_ERROR, store.jobStatus(alice, second)!!.failure)
        assertEquals(ModelLookup.NotDone, store.model(alice, second))
        assertEquals("no job folder is left behind", 0, work.listFiles()!!.size)
    }

    @Test
    fun samples_deleted_while_the_trainer_runs_never_produce_a_done_job() = runBlocking {
        fill(10, 10)
        val gate = CompletableDeferred<Unit>()
        val trainer = RecordingTrainer(gate = gate)
        val job = store.startJob(alice).status.jobId
        val worker = TrainingWorker(store, trainer, work)
        val run = async(Dispatchers.Default) { worker.drain() }
        trainer.started.await()
        store.deleteSamples(alice)
        gate.complete(Unit)
        run.await()
        val status = store.jobStatus(alice, job)!!
        assertEquals(TrainingJobState.FAILED, status.state)
        assertEquals(TrainingJobFailure.TOO_FEW_SAMPLES, status.failure)
        assertEquals("no model from deleted samples", ModelLookup.NotDone, store.model(alice, job))
    }

    /** A trainer that answers a fixed outcome and writes nothing. */
    private class OutcomeTrainer(private val answer: TrainerOutcome) : Trainer {
        override suspend fun train(input: File, output: File): TrainerOutcome = answer
    }

    /** The messages the worker's logger emits while [body] runs. */
    private suspend fun workerLog(body: suspend () -> Unit): List<String> {
        val logger = Logger.getLogger("dev.breaker.server.training.worker")
        val seen = CopyOnWriteArrayList<String>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                seen.add(record.getMessage())
            }

            override fun flush() {}

            override fun close() {}
        }
        logger.addHandler(handler)
        try {
            body()
        } finally {
            logger.removeHandler(handler)
        }
        return seen.toList()
    }

    @Test
    fun a_runner_that_does_not_answer_ends_training_error_and_the_log_says_runner_unresponsive() = runBlocking {
        fill(10, 10)
        val job = store.startJob(alice).status.jobId
        val messages = workerLog { TrainingWorker(store, OutcomeTrainer(TrainerOutcome.RUNNER_UNRESPONSIVE), work).drain() }
        assertEquals(TrainingJobFailure.TRAINING_ERROR, store.jobStatus(alice, job)!!.failure)
        assertTrue("the log must say the runner did not answer: $messages", messages.any { it.contains("runner unresponsive") })
        assertFalse("the log must carry no job id: $messages", messages.any { it.contains(job) })
    }

    @Test
    fun a_failed_trainer_is_logged_as_training_error_without_the_runner_wording() = runBlocking {
        fill(10, 10)
        val job = store.startJob(alice).status.jobId
        val messages = workerLog { TrainingWorker(store, OutcomeTrainer(TrainerOutcome.FAILED), work).drain() }
        assertEquals(TrainingJobFailure.TRAINING_ERROR, store.jobStatus(alice, job)!!.failure)
        assertTrue("the job end must be logged, or the absence below proves nothing: $messages", messages.any { it.contains("training_error") })
        assertFalse("a trainer failure must not claim an unresponsive runner: $messages", messages.any { it.contains("runner unresponsive") })
    }

    /** A trainer that never answers and reports what it says about a missed cancel acknowledgement. */
    private class StuckTrainer(override val unresponsiveAfterCancel: Boolean) : Trainer {
        val started = CompletableDeferred<Unit>()

        override suspend fun train(input: File, output: File): TrainerOutcome {
            started.complete(Unit)
            awaitCancellation()
        }
    }

    @Test
    fun a_cancelled_run_whose_runner_missed_the_cancel_logs_runner_unresponsive_without_a_job_id() = runBlocking {
        fill(10, 10)
        val job = store.startJob(alice).status.jobId
        val trainer = StuckTrainer(unresponsiveAfterCancel = true)
        val worker = TrainingWorker(store, trainer, work)
        val messages = workerLog {
            val run = async(Dispatchers.Default) { worker.drain() }
            trainer.started.await()
            run.cancelAndJoin()
        }
        assertTrue("the log must say the runner missed the cancel: $messages", messages.any { it.contains("runner unresponsive") })
        assertFalse("the log must carry no job id: $messages", messages.any { it.contains(job) })
        assertEquals("a cancelled job is not written as failed; it stays running", TrainingJobState.RUNNING, store.jobStatus(alice, job)!!.state)
    }

    /** A trainer that fails with an Error, which the worker must record like any other failure. */
    private class ErrorTrainer : Trainer {
        override suspend fun train(input: File, output: File): TrainerOutcome {
            throw AssertionError("trainer fault")
        }
    }

    @Test
    fun a_trainer_error_ends_the_job_as_training_error_and_the_drain_returns() = runBlocking {
        fill(10, 10)
        val job = store.startJob(alice).status.jobId
        TrainingWorker(store, ErrorTrainer(), work).drain()
        val status = store.jobStatus(alice, job)!!
        assertEquals("the job must not be left running", TrainingJobState.FAILED, status.state)
        assertEquals(TrainingJobFailure.TRAINING_ERROR, status.failure)
        assertEquals("no job folder is left behind", 0, work.listFiles()!!.size)
    }

    /**
     * A store with ten usable clips of each phrase, whose first failure write is refused and whose next
     * one is kept. Every other call is the plain answer.
     */
    private class RefusingFirstFinishStore : WorkerStore {
        private val queued = ClaimedJob("job-refusing", 11L, 0L)
        val claims = AtomicInteger()
        val finishFailedCalls = AtomicInteger()
        val recorded = CopyOnWriteArrayList<TrainingJobFailure>()

        override suspend fun claimNext(): ClaimedJob? = if (claims.getAndIncrement() == 0) queued else null

        override suspend fun samplesFor(accountId: Long, generation: Long): List<StoredSample>? =
            (1..10).map { StoredSample(TrainingKind.WAKE, "w$it", Fixtures.wav()) } +
                (1..10).map { StoredSample(TrainingKind.SEND, "s$it", Fixtures.wav()) }

        override suspend fun finishFailed(job: ClaimedJob, failure: TrainingJobFailure) {
            if (finishFailedCalls.incrementAndGet() == 1) throw IllegalStateException("the store refused the write")
            recorded.add(failure)
        }

        override suspend fun finishDone(job: ClaimedJob, archive: ByteArray, sha256: String, samplesUsed: Int): Boolean = true
    }

    /** A store whose claims answer nothing queued, except that the first claim throws when [faultFirst] is set. */
    private class ClaimFaultStore(private val faultFirst: Boolean) : WorkerStore {
        val claims = AtomicInteger()
        val faulted = CompletableDeferred<Unit>()

        override suspend fun claimNext(): ClaimedJob? {
            val n = claims.incrementAndGet()
            if (faultFirst && n == 1) {
                faulted.complete(Unit)
                throw IllegalStateException("the store refused the claim")
            }
            return null
        }

        override suspend fun samplesFor(accountId: Long, generation: Long): List<StoredSample>? = null

        override suspend fun finishFailed(job: ClaimedJob, failure: TrainingJobFailure) {
            throw IllegalStateException("not reached: no job is claimed")
        }

        override suspend fun finishDone(job: ClaimedJob, archive: ByteArray, sha256: String, samplesUsed: Int): Boolean = false
    }

    /**
     * Test (1) of the resilience pair: the trainer throws, and the store refuses the first failure write.
     * The worker must try the write a second time, so the job is recorded failed after exactly 2 calls.
     * Against the old code this file does not compile (TrainingWorker took the concrete store class); with
     * the seam it passes, and the mutant that drops the retry loop (FINISH_ATTEMPTS = 1) must turn it red.
     */
    @Test
    fun a_trainer_that_throws_is_recorded_failed_after_one_refused_write_is_retried() = runBlocking {
        val store = RefusingFirstFinishStore()
        TrainingWorker(store, ErrorTrainer(), work, failRetryMillis = 1L).drain()
        assertEquals("the failure write is tried a second time after the refusal", 2, store.finishFailedCalls.get())
        assertEquals(listOf(TrainingJobFailure.TRAINING_ERROR), store.recorded.toList())
    }

    /**
     * Test (2) of the resilience pair: the first claim throws; the queue loop must go on and claim again
     * once the worker is woken. Against the current source it passes (run() already catches Throwable).
     * The mutant that removes the catch in run() must turn it red: the exception escapes the launched loop
     * and fails the test, and no second claim comes.
     */
    @Test
    fun the_queue_loop_keeps_running_after_a_claim_throws() = runBlocking {
        val store = ClaimFaultStore(faultFirst = true)
        val worker = TrainingWorker(store, OutcomeTrainer(TrainerOutcome.FAILED), work)
        val loop = launch(Dispatchers.Default) { worker.run() }
        try {
            withTimeout(5_000) { store.faulted.await() }
            worker.wake()
            withTimeout(5_000) {
                while (store.claims.get() < 2) delay(5)
            }
        } finally {
            loop.cancelAndJoin()
        }
        assertEquals("the loop must claim again after the fault, once per wake", 2, store.claims.get())
    }

    /** Control for the test above: with no fault, the loop claims once at start and once per wake. */
    @Test
    fun a_claim_that_never_throws_is_made_once_per_wake() = runBlocking {
        val store = ClaimFaultStore(faultFirst = false)
        val worker = TrainingWorker(store, OutcomeTrainer(TrainerOutcome.FAILED), work)
        val loop = launch(Dispatchers.Default) { worker.run() }
        try {
            withTimeout(5_000) {
                while (store.claims.get() < 1) delay(5)
            }
            worker.wake()
            withTimeout(5_000) {
                while (store.claims.get() < 2) delay(5)
            }
        } finally {
            loop.cancelAndJoin()
        }
        assertEquals("one claim at start and one per wake", 2, store.claims.get())
    }

    @Test
    fun a_refused_input_ends_training_error_and_the_log_says_input_refused() = runBlocking {
        fill(10, 10)
        val job = store.startJob(alice).status.jobId
        val messages = workerLog { TrainingWorker(store, OutcomeTrainer(TrainerOutcome.INPUT_REFUSED), work).drain() }
        assertEquals(TrainingJobFailure.TRAINING_ERROR, store.jobStatus(alice, job)!!.failure)
        assertTrue("the log must say the input was refused: $messages", messages.any { it.contains("training_error (input refused)") })
        assertFalse("the log must carry no job id: $messages", messages.any { it.contains(job) })
    }
}
