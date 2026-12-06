package dev.breaker.server.training.worker

import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.db.TrainingDatabase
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
}
