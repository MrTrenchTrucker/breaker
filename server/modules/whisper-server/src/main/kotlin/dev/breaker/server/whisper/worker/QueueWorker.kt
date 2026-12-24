package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.jobs.ClaimedJob
import dev.breaker.server.whisper.jobs.JobGoneException
import dev.breaker.server.whisper.jobs.JobPolicy
import dev.breaker.server.whisper.jobs.JobStoreOps
import dev.breaker.server.whisper.jobs.SealedCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.logging.Logger

/**
 * Runs the queued jobs. With the default of one [workers] loop they run strictly one at a time,
 * in creation order: the next job is claimed only after the previous one has returned, including
 * all of its retries. With N loops (BREAKER_WHISPER_WORKERS, ADR-052) up to N run at once; the
 * store's claim rule keeps two jobs of one account from ever running together, so each account's
 * jobs still start in order. Recovery runs once, before any loop claims.
 *
 * A failed call is made again after [JobPolicy.RETRY_DELAY], up to [JobPolicy.MAX_ATTEMPTS] calls; a
 * failure that is not [ForwardOutcome.Failure.retryable] (a request timeout) ends the job at once.
 *
 * Before each claim [setting] says which service the next job goes to. While the service is switched off, or no
 * setting is known, nothing is claimed: a claim counts an attempt and holds a slot, so the wait has to come first.
 * The jobs stay queued with their audio, and the setting is asked for again after [ServiceSetting.KEEP], since no
 * wake-up tells of a changed setting. A job keeps the service it started with for all of its attempts.
 *
 * Every store call is wrapped by [retryingStoreCall]: a store that throws is retried after
 * [JobPolicy.RETRY_DELAY], so a store outage stalls the worker instead of killing its loop,
 * and an interrupted job is never abandoned. A cancellation always breaks out (it is
 * rethrown before any retry), so a shutdown still leaves the job processing to be recovered.
 *
 * A job whose row is gone (its account is erased) ends quietly at the next store call, or before the next retry
 * pause: nothing is retried, logged or stored. A forward that is under way is not cancelled; its result is dropped.
 */
class QueueWorker internal constructor(
    private val store: JobStoreOps,
    private val forwarder: TranscriptionForwarder,
    private val pause: Pause = Pause.REAL,
    private val workers: Int = 1,
    private val sealer: ResultSealer = BoxResultSealer(),
    /** Runs once after a job's result and its sealed copy are stored; it must not block. */
    private val onSealedCopyStored: () -> Unit = {},
    /** The service for the next job; null means there is no setting to ask and the forwarder uses its own config. */
    private val setting: suspend () -> ServiceAnswer? = { null },
) {
    init {
        require(workers in 1..MAX_WORKERS) { "whisper-server: the worker count must be 1..$MAX_WORKERS, was $workers" }
    }

    // Conflated: a wake-up sent while the worker is busy is kept, so an enqueue that lands
    // between the last empty claim and the wait is never lost, and many wake-ups cost one.
    private val wakeUps: Channel<Unit> = Channel(Channel.CONFLATED)

    /**
     * Takes the oldest queued job and carries it to done or failed; false when none was queued. While no service may
     * be used it waits once instead and answers true, so that the loop asks again.
     */
    suspend fun runOnce(): Boolean {
        val target: DownstreamConfig? = when (val answer = setting()) {
            null -> null
            is ServiceAnswer.Use -> answer.target
            is ServiceAnswer.SwitchedOff, is ServiceAnswer.Unknown -> {
                pause.pause(ServiceSetting.KEEP)
                return true
            }
        }
        val claimed = try {
            retryingStoreCall("claimNext", null) { store.claimNext() }
        } catch (exhausted: StoreExhausted) {
            // The store gave up on the claim; there is no job to carry and the slot is free.
            return true
        } ?: return false
        // With more than one loop, a claim may leave room for another: wake a peer so an idle loop
        // tries the next job instead of waiting for the next enqueue. One loop never needs this.
        if (workers > 1) wake()
        return try {
            carryJob(claimed, claimed.job.id, target)
        } catch (gone: JobGoneException) {
            true
        } catch (exhausted: StoreExhausted) {
            // A store seam gave up mid-job: the job is already failed by failJobOnExhaustion and
            // the slot is free.
            true
        }
    }

    /** Carries a claimed job to done or failed, every attempt at [target]; a [StoreExhausted] escapes to [runOnce]. */
    private suspend fun carryJob(claimed: ClaimedJob, jobId: Long, target: DownstreamConfig?): Boolean {
        var attempt = claimed.job.attempts
        var isFirst = true
        // The seal target is read once per job, before the first forward, so a store outage fails the
        // job before any transcription runs. Null means the job has no copy to make.
        val sealKey: String? = retryingStoreCall("sealTarget", jobId) { store.sealTarget(jobId) }
        while (true) {
            // The claim already counted the first attempt.
            if (!isFirst) {
                retryingStoreCall("beginRetryAttempt", jobId) { store.beginRetryAttempt(jobId) }
            }
            isFirst = false
            val outcome: ForwardOutcome = forwardOnce(ForwardRequest(jobId, claimed.audio, attempt, claimed.language, target))
            val failure: ForwardOutcome.Failure = when (outcome) {
                is ForwardOutcome.Success -> {
                    // Hold the result and retry only the write: a re-forward would run the service
                    // again, so the outcome is captured and the write alone is retried until it lands.
                    val copy: SealedCopy? = sealedCopyFor(claimed, sealKey, outcome)
                    if (copy == null) {
                        retryingStoreCall("complete", jobId) { store.complete(jobId, outcome.result) }
                    } else {
                        val sealed: SealedCopy = copy
                        retryingStoreCall("complete", jobId) { store.completeWithSealed(jobId, outcome.result, sealed) }
                        announceSealedCopy()
                    }
                    reportCapRefusals()
                    return true
                }
                is ForwardOutcome.Failure -> outcome
            }
            if (attempt >= JobPolicy.MAX_ATTEMPTS || !failure.retryable) {
                val count = if (attempt == 1) "1 attempt" else "$attempt attempts"
                val text = "failed after $count: ${failureTextOf(failure)}".take(JobPolicy.ERROR_TEXT_LIMIT)
                retryingStoreCall("fail", jobId) { store.fail(jobId, text) }
                return true
            }
            if (!stillThere(jobId)) return true
            // The job stays processing during the wait, so the next job cannot start.
            pause.pause(JobPolicy.RETRY_DELAY)
            attempt += 1
        }
    }

    private suspend fun stillThere(jobId: Long): Boolean =
        retryingStoreCall("stillThere", jobId) { store.stillThere(jobId) }

    /**
     * Drains the store's sealed-copy cap refusals after a job landed and logs one line when any
     * were refused: fixed text and the count only (ADR-060). Quiet when nothing was refused, so
     * the line never names a copy, an id or a message.
     */
    private suspend fun reportCapRefusals() {
        val refused = retryingStoreCall("takeSealedCapRefusals", null) { store.takeSealedCapRefusals() }
        if (refused > 0) {
            logWorkerLine("sealed copy refused by the outbox row cap: $refused")
        }
    }

    /**
     * Recovers jobs a previous process left processing, then works until cancelled with [workers]
     * loops. Call it once per process, at start: a second recovery would requeue a job that a
     * running loop still holds. Recovery is retried until it returns, so no loop claims anything
     * while recovery is still fighting a store outage.
     */
    suspend fun run() {
        recoverInterrupted()
        if (workers == 1) {
            loop()
        } else {
            coroutineScope {
                repeat(workers) { launch { loop() } }
            }
        }
    }

    private suspend fun loop(): Nothing {
        while (true) {
            while (runOnce()) {
                // keep draining the queue
            }
            wakeUps.receive()
        }
    }

    /** Tells a waiting [run] that a job was enqueued. Safe from any thread and never blocks. */
    fun wake() {
        wakeUps.trySend(Unit)
    }

    /**
     * Calls one store seam until it returns or the coroutine is cancelled. A throw is logged
     * (job id and exception class only) and retried after [JobPolicy.RETRY_DELAY]. The attempts
     * are bounded to [MAX_STORE_ATTEMPTS]: after that many, the call is given up. A wrapped
     * call that carries a job fails that job with a plain reason first, then throws
     * [StoreExhausted] so the caller frees the single slot instead of looping forever. A
     * [CancellationException] is a shutdown and is always rethrown first, so it is never
     * swallowed. The pause is outside the try, so a cancel during the back-off breaks out too.
     */
    private suspend fun <T> retryingStoreCall(op: String, jobId: Long?, call: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return call()
            } catch (cancellation: CancellationException) {
                currentCoroutineContext().ensureActive()
                throw cancellation
            } catch (gone: JobGoneException) {
                throw gone
            } catch (failure: Exception) {
                attempt += 1
                logStoreFailure(op, jobId, failure)
                if (attempt >= MAX_STORE_ATTEMPTS) {
                    if (jobId != null) failJobOnExhaustion(jobId)
                    throw StoreExhausted(op, jobId)
                }
                pause.pause(JobPolicy.RETRY_DELAY)
            }
        }
    }

    /**
     * Fails [jobId] after its store call exhausted its retry budget. The store is failing, so
     * the fail call is itself guarded (it cannot loop) and a cancel still breaks out. The reason
     * is plain: a store exception message can carry a path or a key, so it is never copied in.
     */
    private suspend fun failJobOnExhaustion(jobId: Long) {
        try {
            store.fail(jobId, "store call failed after $MAX_STORE_ATTEMPTS attempts".take(JobPolicy.ERROR_TEXT_LIMIT))
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // The store is down; the job stays processing and the next recovery requeues it.
        }
    }

    private fun logStoreFailure(op: String, jobId: Long?, failure: Throwable) {
        val where = if (jobId == null) "store.$op failed" else "store.$op failed for job $jobId"
        // Only the class name is kept: a store exception message can carry a path or a key.
        val name = failure::class.simpleName ?: "Exception"
        logger.warning("$where ($name)")
    }

    /**
     * A wrapped store call used up all of its [MAX_STORE_ATTEMPTS] without returning. The job,
     * if any, is already failed by the caller of [retryingStoreCall]; the slot is free. A
     * [CancellationException] is never this.
     */
    private class StoreExhausted(val op: String, val jobId: Long?) : RuntimeException()

    private suspend fun recoverInterrupted() {
        try {
            retryingStoreCall("recoverInterrupted", null) { store.recoverInterrupted() }
        } catch (exhausted: StoreExhausted) {
            // The store gave up on recovery at start: skip it and start working. A later
            // recovery (or the next start) retries it; the interrupted jobs stay processing.
        }
    }

    private suspend fun forwardOnce(request: ForwardRequest): ForwardOutcome {
        try {
            return forwarder.forward(request)
        } catch (failure: Exception) {
            if (failure is CancellationException) {
                // A real cancel is a shutdown, not a failed job: ensureActive rethrows it, the job
                // stays processing and is recovered at the next start. A cancellation that came
                // from inside the forwarder while this coroutine is still active (for example a
                // timeout the forwarder set on its own call) is just a failed attempt.
                currentCoroutineContext().ensureActive()
            }
            // Only the class name is kept: the message of a client exception can hold a URL or a key.
            val name: String = failure::class.simpleName ?: "Exception"
            return ForwardOutcome.Failure("the transcription service call failed ($name)")
        }
    }

    /**
     * The sealed copy of a finished result, or null when the job has no seal target or the sealer
     * makes none. What gets sealed is the body of [sealedCopyBody], not the result the requester
     * reads; its time is the queueing time of the job. A cancel is rethrown first. Any other
     * exception is one log line with its class name, and the job then completes without a copy.
     */
    private fun sealedCopyFor(claimed: ClaimedJob, keyText: String?, outcome: ForwardOutcome.Success): SealedCopy? {
        if (keyText == null) return null
        return try {
            val body: ByteArray = sealedCopyBody(
                outcome.text ?: outcome.result,
                outcome.durationMs ?: 0L,
                claimed.job.createdAt.toEpochMilli(),
            )
            sealer.sealFor(claimed.job.ownerAccountId, keyText, body.decodeToString())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logWorkerLine("sealed copy failed (" + (failure::class.simpleName ?: "Exception") + ")")
            null
        }
    }

    /** The job is done when this runs, so a failing callback is one log line and nothing more. */
    private fun announceSealedCopy() {
        try {
            onSealedCopyStored()
        } catch (failure: Exception) {
            logWorkerLine("sealed copy wake failed (" + (failure::class.simpleName ?: "Exception") + ")")
        }
    }

    private fun failureTextOf(failure: ForwardOutcome.Failure): String {
        if (failure.reason.isBlank()) {
            return BLANK_REASON_TEXT
        }
        return failure.reason.take(JobPolicy.ERROR_TEXT_LIMIT)
    }

    private val logger: Logger = Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker")

    private companion object {
        const val BLANK_REASON_TEXT: String = "the transcription service reported a failure"

        /**
         * How many times one wrapped store call is attempted before it is given up. Bounded, not
         * a policy: it is the ceiling on the retry loop, so a store that never recovers frees the
         * single slot instead of holding it forever. The forwarder's own retry budget
         * ([JobPolicy.MAX_ATTEMPTS]) is separate and untouched.
         */
        const val MAX_STORE_ATTEMPTS: Int = 10

        /** The most worker loops one process runs (BREAKER_WHISPER_WORKERS, ADR-052). */
        const val MAX_WORKERS: Int = 16
    }
}

/** Logs one worker-loop line: fixed text and counts only, never a message, an id or a payload. */
internal fun logWorkerLine(line: String) {
    Logger.getLogger("dev.breaker.server.whisper.worker.QueueWorker").warning(line)
}
