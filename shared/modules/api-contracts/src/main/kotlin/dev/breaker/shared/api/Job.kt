package dev.breaker.shared.api

/**
 * A transcription job.
 *
 * Mirrors the `Job` schema in the OpenAPI spec.
 * The `result` field is non-null exactly when status is DONE (enforced below, both ways).
 * The `error` field carries the failure reason and is non-null exactly
 * when status is FAILED (enforced below, both ways).
 * The `queuePosition` field (`queue_position`) is the job's place in the queue, 1 = next; it may be
 * set only while status is QUEUED, and is then at least 1 (enforced below).
 */
data class Job(
    val status: JobStatus,
    val result: TranscriptionResult? = null,
    val error: String? = null,
    val queuePosition: Int? = null
) {
    init {
        require((status == JobStatus.DONE) == (result != null)) {
            "Job result must be set exactly when status is done"
        }
        require((status == JobStatus.FAILED) == (error != null)) {
            "Job error must be set exactly when status is failed"
        }
        require(queuePosition == null || (status == JobStatus.QUEUED && queuePosition >= 1)) {
            "Job queue position must be at least 1 and set only while status is queued"
        }
    }
}
