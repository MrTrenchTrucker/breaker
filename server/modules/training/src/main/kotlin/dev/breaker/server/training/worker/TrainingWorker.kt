package dev.breaker.server.training.worker

import dev.breaker.server.training.audio.WavCheck
import dev.breaker.server.training.model.ArchiveCheck
import dev.breaker.server.training.store.ClaimedJob
import dev.breaker.server.training.trainer.Trainer
import dev.breaker.server.training.trainer.TrainerOutcome
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingKind
import dev.breaker.shared.api.training.TrainingContract
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
 * Each job runs as a child of the loop, so the erase of its account can stop it ([stopJobOf]) while the
 * loop lives on. Folders a stopped process left under [workRoot] are cleared before the first claim.
 *
 * The log holds events only: no account, job or sample id, no path and no exception text (F32).
 * The worker waits on a signal ([wake]), never on a clock.
 */
internal class TrainingWorker(
    private val store: WorkerStore,
    private val trainer: Trainer,
    private val workRoot: File,
    private val failRetryMillis: Long = 1_000L,
) {
    private val signal = Channel<Unit>(Channel.CONFLATED)

    /** The job in hand. [erased] is set before an erase of its account stops it. */
    private class Running(val accountId: Long, val child: Job) {
        @Volatile
        var erased = false
    }

    private val current = AtomicReference<Running?>(null)

    /** Folders of erased jobs that could not be removed yet, so that a repeated erase tries them again. */
    private val leftFolders = ConcurrentHashMap<Long, Set<String>>()

    /**
     * Stops the job of the account, if one runs, and waits at most [waitMillis] for its end. True when no
     * job of the account runs any more, so its work folder and its spool copies are gone. A job whose row
     * is still there (started after the erase) ends failed with training_error.
     */
    suspend fun stopJobOf(accountId: Long, waitMillis: Long = 2_000): Boolean {
        val running = current.get()
        if (running == null || running.accountId != accountId) return true
        running.erased = true
        running.child.cancel()
        return withTimeoutOrNull(waitMillis) { running.child.join() } != null
    }

    /** Removes the work folders of the account's erased jobs. False while one of them is still there. */
    suspend fun clearWorkFolders(accountId: Long, jobIds: List<String>): Boolean = withContext(Dispatchers.IO) {
        val left = (leftFolders[accountId].orEmpty() + jobIds)
            .filterNot { removeWorkFolder(File(workRoot, it)) }
            .toSet()
        if (left.isEmpty()) leftFolders.remove(accountId) else leftFolders[accountId] = left
        left.isEmpty()
    }

    /** Accounts with a job folder the runner has not answered for, with the time the folder went. */
    private val unanswered = ConcurrentHashMap<Long, Long>()

    /**
     * False while the runner may still hold clips of the account: it has not answered for a job folder
     * that is gone and has shown no sign since. Kept in memory only.
     */
    suspend fun runnerLetGo(accountId: Long): Boolean = withContext(Dispatchers.IO) {
        val removedAt = unanswered[accountId] ?: return@withContext true
        val seen = trainer.runnerHasSeen(removedAt)
        if (seen) unanswered.remove(accountId, removedAt)
        seen
    }

    /** Asks the worker to look at the queue. Never blocks; many calls fold into one. */
    fun wake() {
        signal.trySend(Unit)
    }

    /** Runs until cancelled. A job running at cancellation stays running and is recovered on the next start. */
    suspend fun run() {
        withContext(Dispatchers.IO) { sweepWorkRoot(workRoot) }
        while (true) {
            try {
                drain()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                LOG.info("training worker: the queue loop hit a fault; waiting for the next wake")
            }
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

    /** Runs the job as a child, known by its account before the child reads a sample. */
    private suspend fun process(job: ClaimedJob): Unit = coroutineScope {
        val child = launch(start = CoroutineStart.LAZY) { runClaimed(job) }
        val running = Running(job.accountId, child)
        current.set(running)
        try {
            child.join()
            // Stopped by an erase: a row that is still there must not stay running and block the queue.
            if (running.erased && child.isCancelled) finishFailedWithRetry(job, TrainingJobFailure.TRAINING_ERROR)
        } finally {
            current.set(null)
        }
    }

    private suspend fun runClaimed(job: ClaimedJob) {
        val folder = File(workRoot, job.jobId)
        try {
            val ended = runJob(job, folder)
            LOG.info("training job ended: $ended")
        } catch (cancellation: CancellationException) {
            // The job stays running for the next start to recover; the log says a runner missed the cancel.
            if (trainer.unresponsiveAfterCancel) {
                LOG.info("training job ended: cancelled (runner unresponsive after cancel)")
            }
            throw cancellation
        } catch (_: Throwable) {
            LOG.info("training job ended: training_error (worker fault)")
            finishFailedWithRetry(job, TrainingJobFailure.TRAINING_ERROR)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { folder.deleteRecursively() }
        }
    }

    /**
     * Records a failed job. A store that refuses the write is asked again, up to [FINISH_ATTEMPTS]
     * tries in all, [failRetryMillis] apart. When every try is refused the job stays running and the
     * next start recovers it; the log says so, with no exception text.
     */
    private suspend fun finishFailedWithRetry(job: ClaimedJob, failure: TrainingJobFailure) {
        for (attempt in 1..FINISH_ATTEMPTS) {
            try {
                store.finishFailed(job, failure)
                return
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                if (attempt < FINISH_ATTEMPTS) {
                    delay(failRetryMillis)
                }
            }
        }
        LOG.info("training job ended: training_error (could not record the failure)")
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
        val outcome = try {
            trainer.train(input, output)
        } finally {
            trainer.leftUnansweredAt?.let { unanswered[job.accountId] = it }
        }
        if (outcome != TrainerOutcome.WROTE_ARCHIVE) {
            // The wire failure stays training_error; the log says a wedged runner apart from a trainer failure.
            store.finishFailed(job, TrainingJobFailure.TRAINING_ERROR)
            return when (outcome) {
                TrainerOutcome.RUNNER_UNRESPONSIVE -> "training_error (runner unresponsive)"
                TrainerOutcome.INPUT_REFUSED -> "training_error (input refused)"
                else -> "training_error"
            }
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
        const val FINISH_ATTEMPTS = 3
    }
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
