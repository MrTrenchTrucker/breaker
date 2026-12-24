package dev.breaker.server.training.trainer

import java.io.File

/** What a trainer run answered. */
internal enum class TrainerOutcome {
    /** The trainer exited 0 and wrote the output file. The archive is still checked after this. */
    WROTE_ARCHIVE,

    /** Any other end: a non-zero exit, no output, a timeout, or a trainer that could not start. */
    FAILED,

    /** The runner did not answer in time; ops restart it; not a trainer failure. */
    RUNNER_UNRESPONSIVE,

    /** The input folder is over a count, per-file or total cap. Nothing was copied to the spool. */
    INPUT_REFUSED,
}

/**
 * The trainer port (ADR-057, proposed). [input] holds `wake/` and `send/`, each with the usable
 * 16 kHz mono WAV clips of one phrase; the trainer writes the model archive (tar.bz2, the phone's
 * user keyword layout) to [output].
 */
internal interface Trainer {
    suspend fun train(input: File, output: File): TrainerOutcome

    /**
     * True when the last run was cancelled and the runner never acknowledged the cancel, even after a
     * re-ask. The worker logs it. The job is not written as failed here: it stays running for the next
     * start to recover.
     */
    val unresponsiveAfterCancel: Boolean
        get() = false

    /**
     * When the last run's job folder went before the runner had answered for it, in wall clock
     * milliseconds; null when it had answered or never had the folder. Until [runnerHasSeen] says
     * otherwise, the runner may still hold the job's clips.
     */
    val leftUnansweredAt: Long?
        get() = null

    /** True when the runner has given a sign, clearly after [removedAt], that it holds nothing of that job. */
    fun runnerHasSeen(removedAt: Long): Boolean = true
}

/** No trainer configured: every run fails, so a job with enough samples ends as training_error. */
internal object NoTrainer : Trainer {
    override suspend fun train(input: File, output: File): TrainerOutcome = TrainerOutcome.FAILED
}
