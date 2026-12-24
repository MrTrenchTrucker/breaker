package dev.breaker.server.whisper.jobs

import java.time.Instant

/** Metadata only: never the audio, never the result. */
internal class Job(
    val id: Long,
    val ownerAccountId: Long,
    val status: JobStatus,
    val attempts: Int,
    val error: String?,
    val createdAt: Instant,
    val startedAt: Instant?,
    val finishedAt: Instant?,
)

/** [language] is the primary language subtag the caller asked for, or null to let the service detect it. */
internal class ClaimedJob(val job: Job, val audio: ByteArray, val language: String? = null) {
    // Logs and failure messages must never carry the audio: only the id.
    override fun toString(): String = "ClaimedJob(id=${job.id})"
}

internal sealed class JobPoll {
    // No such job and a job of another owner give this one answer, so a caller
    // cannot probe which ids exist.
    object NotFound : JobPoll()

    // position: 1 + the queued jobs of every account created before this one; set only while queued and only when the room is one.
    class Pending(val status: JobStatus, val position: Int? = null) : JobPoll()

    class Failed(val error: String) : JobPoll()

    // Only the first fetch gets this; the stored result has just been deleted.
    class Result(val text: String) : JobPoll() {
        override fun toString(): String = "JobPoll.Result(redacted)"
    }

    // Done, but the result was already fetched or has expired.
    object ResultGone : JobPoll()
}

internal open class IllegalJobTransitionException(message: String) : IllegalStateException(message)

/** The job's row is gone: its account is erased. */
internal class JobGoneException(message: String) : IllegalJobTransitionException(message)
