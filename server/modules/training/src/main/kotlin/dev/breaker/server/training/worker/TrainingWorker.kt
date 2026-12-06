package dev.breaker.server.training.worker

import dev.breaker.server.training.audio.WavCheck
import dev.breaker.server.training.model.ArchiveCheck
import dev.breaker.server.training.store.ClaimedJob
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.trainer.Trainer
import dev.breaker.server.training.trainer.TrainerOutcome
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingKind
import dev.breaker.shared.api.training.TrainingContract
import java.io.File
import java.security.MessageDigest
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/**
 * The one training worker: it runs queued jobs one at a time, oldest first, across all accounts.
 *
 * For each job it reads the account's samples (none when they were deleted since the job
 * started), keeps the clips [WavCheck] accepts, and ends the job failed with too_few_samples
 * when either phrase has fewer than [TrainingContract.MIN_SAMPLES_PER_KIND]. Otherwise it writes
 * the clips to a folder of the job under [workRoot], runs the [trainer], checks the archive
 * ([ArchiveCheck]) and stores it as the account's model. Any failure of the trainer, the archive
 * or the disk ends the job failed with training_error. The job's folder is deleted afterwards
 * whatever happened, so no sample stays on disk outside the database.
 *
 * The log holds events only: no account, job or sample id, no path and no exception text (F32).
 * The worker waits on a signal ([wake]), never on a clock.
 */
internal class TrainingWorker(
    private val store: TrainingStore,
    private val trainer: Trainer,
    private val workRoot: File,
) {
    private val signal = Channel<Unit>(Channel.CONFLATED)

    /** Asks the worker to look at the queue. Never blocks; many calls fold into one. */
    fun wake() {
        signal.trySend(Unit)
    }

    /** Runs until cancelled. A job running at cancellation stays running and is recovered on the next start. */
    suspend fun run() {
        while (true) {
            drain()
            signal.receive()
        }
    }

    /** Runs every queued job, then returns. Used by [run] and by tests. */
    suspend fun drain() {
        while (true) {
            val job = store.claimNext() ?: return
            process(job)
        }
    }

    private suspend fun process(job: ClaimedJob) {
        val folder = File(workRoot, job.jobId)
        try {
            val ended = runJob(job, folder)
            LOG.info("training job ended: $ended")
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            LOG.info("training job ended: training_error (worker fault)")
            try {
                store.finishFailed(job, TrainingJobFailure.TRAINING_ERROR)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // The store is failing too; the job stays running and is recovered on the next start.
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { folder.deleteRecursively() }
        }
    }

    /** Answers the wire text of how the job ended, for the event log. */
    private suspend fun runJob(job: ClaimedJob, folder: File): String {
        val samples = store.samplesFor(job.accountId, job.generation)
        if (samples == null) {
            store.finishFailed(job, TrainingJobFailure.TOO_FEW_SAMPLES)
            return "too_few_samples"
        }
        val usable = samples.filter { WavCheck.isTrainingClip(it.bytes) }
        val perKind = TrainingKind.entries.associateWith { kind -> usable.count { it.kind == kind } }
        if (perKind.values.any { it < TrainingContract.MIN_SAMPLES_PER_KIND }) {
            store.finishFailed(job, TrainingJobFailure.TOO_FEW_SAMPLES)
            return "too_few_samples"
        }
        val input = File(folder, "input")
        val output = File(folder, "model.tar.bz2")
        withContext(Dispatchers.IO) {
            folder.deleteRecursively()
            for (kind in TrainingKind.entries) {
                val dir = File(input, kind.name.lowercase())
                check(dir.mkdirs()) { "training: could not make the work folder" }
            }
            for (sample in usable) {
                File(File(input, sample.kind.name.lowercase()), "${sample.sampleId}.wav").writeBytes(sample.bytes)
            }
        }
        if (trainer.train(input, output) != TrainerOutcome.WROTE_ARCHIVE) {
            store.finishFailed(job, TrainingJobFailure.TRAINING_ERROR)
            return "training_error"
        }
        val archive = withContext(Dispatchers.IO) {
            val size = output.length()
            if (size < 1 || size > TrainingContract.MAX_MODEL_BYTES) null else output.readBytes()
        }
        if (archive == null || ArchiveCheck.check(archive) != null) {
            store.finishFailed(job, TrainingJobFailure.TRAINING_ERROR)
            return "training_error (archive refused)"
        }
        val sha = sha256Hex(archive)
        return if (store.finishDone(job, archive, sha, usable.size)) "done" else "too_few_samples (samples deleted)"
    }

    private companion object {
        val LOG: Logger = Logger.getLogger("dev.breaker.server.training.worker")
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
