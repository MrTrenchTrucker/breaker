package dev.breaker.server.whisper.worker

/**
 * The seam to the configured transcription service. With the default of one worker loop it is
 * called for one job at a time; with BREAKER_WHISPER_WORKERS above 1 (ADR-052) up to that many
 * calls, each for a different account's job, may be open at once, so an implementation must be
 * safe for parallel calls (HttpTranscriptionForwarder keeps no per-call state on the instance).
 */
fun interface TranscriptionForwarder {
    suspend fun forward(request: ForwardRequest): ForwardOutcome
}

/**
 * One call to the transcription service; [attempt] counts from 1; [language] is null to let the service detect it.
 * [target] is the service to call; null means the forwarder's own.
 */
class ForwardRequest(
    val jobId: Long,
    val audio: ByteArray,
    val attempt: Int,
    val language: String? = null,
    val target: DownstreamConfig? = null,
) {
    // The audio must never reach a log line or a failure message through string conversion.
    override fun toString(): String = "ForwardRequest(jobId=$jobId, attempt=$attempt)"
}

sealed class ForwardOutcome {
    /**
     * [result] is the service's reply as opaque text; an empty reply is a failure, not a success.
     * [text] and [durationMs] are what the owner's sealed copy takes from the reply; null means the
     * forwarder reads none, and the copy then takes [result] as its text and 0 as its duration.
     */
    class Success(val result: String, val text: String? = null, val durationMs: Long? = null) : ForwardOutcome() {
        init {
            require(result.isNotBlank()) { "whisper-server: the transcription result is blank" }
        }

        // The result is the caller's private text and must not leak through string conversion.
        override fun toString(): String = "ForwardOutcome.Success(redacted)"
    }

    /**
     * [reason] is stored and shown to the caller as given, so it must already be safe text.
     * [retryable] is false when another call would only wait behind the first one: a service that did
     * not answer in time is busy with the job.
     */
    class Failure(val reason: String, val retryable: Boolean = true) : ForwardOutcome()
}
