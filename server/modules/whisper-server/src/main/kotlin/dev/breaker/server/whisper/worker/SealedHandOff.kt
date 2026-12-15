package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.jobs.SealedCopy

/**
 * The port that hands one sealed copy to the owner's sync-api intake. One call is one request.
 * The port answers with a closed type and may throw only a cancellation: any other failure is
 * [HandOffAnswer.UNAVAILABLE].
 */
internal fun interface SealedHandOff {
    suspend fun send(copy: SealedCopy): HandOffAnswer
}

/**
 * The answer to one hand-off. Each answer stands for one HTTP status of the intake, or for no answer.
 */
internal enum class HandOffAnswer {
    /** 201: the intake stored the copy now. */
    DELIVERED,

    /** 200: the intake already holds a copy with this forward id. */
    ALREADY_HELD,

    /** 409: the account already holds its full number of pending copies. */
    ACCOUNT_FULL,

    /** 404: the intake has no such account. */
    NO_ACCOUNT,

    /** 413: the body or the sealed copy is over the intake's size limit. */
    TOO_LARGE,

    /** 400: the intake refuses the shape of the body or one of its values. */
    BAD_REQUEST,

    /** 403: the intake refuses the service key. */
    BAD_KEY,

    /** Any other status, a failed call, a timeout or no answer at all. */
    UNAVAILABLE
}
