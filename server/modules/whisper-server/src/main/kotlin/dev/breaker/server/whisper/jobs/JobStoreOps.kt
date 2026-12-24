package dev.breaker.server.whisper.jobs

/**
 * The five store operations the queue worker calls, plus four with default bodies. It is the seam
 * the worker depends on instead of the concrete [JobStore], so the worker can be tested against a store that fails
 * and so a store outage is retried by the worker rather than fatal to its loop.
 *
 * Each method is one of the worker's store seams and may throw while the database is
 * unavailable; the worker wraps every call and retries it. The other [JobStore] operations
 * (enqueue, fetch, purgeExpired, get) are served to the job API, not the worker, and are not
 * part of this interface.
 */
internal interface JobStoreOps {
    /** Takes the oldest queued job and marks it processing; null when none was queued. */
    suspend fun claimNext(): ClaimedJob?

    /** Counts one more attempt for a processing job before its next forward; returns the attempt number. */
    suspend fun beginRetryAttempt(jobId: Long): Int

    /** Records a processing job as done, with the result the service returned for it. */
    suspend fun complete(jobId: Long, result: String)

    /** Records a processing job as failed, with the error text of its last attempt. */
    suspend fun fail(jobId: Long, error: String)

    /** At start: fails the exhausted and requeues the interrupted jobs a previous process left processing. */
    suspend fun recoverInterrupted(): Int

    /** False when the job's row is gone with its erased account. The default serves stores that erase nothing. */
    suspend fun stillThere(jobId: Long): Boolean = true

    /**
     * The box public key kept for a job at enqueue, or null when the job has no seal target. A store that erases
     * throws [JobGoneException] for a job whose row is removed.
     */
    suspend fun sealTarget(jobId: Long): String? = null

    /**
     * Records a processing job as done with its result and, when [copy] is not null, writes the sealed copy
     * in the same transaction. The default only serves stores that keep no sealed copies: it refuses one.
     */
    suspend fun completeWithSealed(jobId: Long, result: String, copy: SealedCopy?) {
        if (copy != null) throw UnsupportedOperationException("whisper-server: this store keeps no sealed copies")
        complete(jobId, result)
    }

    /**
     * The number of sealed copies the outbox row cap has refused since the last drain; reading
     * resets the count. The default serves stores that keep no sealed copies: they refuse none.
     */
    suspend fun takeSealedCapRefusals(): Long = 0L
}
