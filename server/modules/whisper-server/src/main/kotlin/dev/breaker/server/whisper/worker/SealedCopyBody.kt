package dev.breaker.server.whisper.worker

import dev.breaker.shared.api.sync.SyncBody
import dev.breaker.shared.api.sync.SyncBodyCodec
import dev.breaker.shared.api.sync.SyncSource

/** The model name in every sealed copy: the server knows no name for the model behind the service. */
internal const val SEALED_COPY_MODEL: String = "server"

/** The largest duration the shared codec takes, in milliseconds. */
private const val MAX_COPY_DURATION_MS: Long = 9007199254740991L

/**
 * The plaintext of the owner's sealed copy: the sync body both clients read, built by the shared
 * codec. Half a surrogate pair in [text] becomes U+FFFD, because the codec refuses it.
 * [createdAtMs] is the queueing time of the job.
 */
internal fun sealedCopyBody(text: String, durationMs: Long, createdAtMs: Long): ByteArray =
    SyncBodyCodec.encodeBody(
        SyncBody(withoutLoneSurrogates(text), SyncSource.SERVER, SEALED_COPY_MODEL, durationMs, createdAtMs),
    )

/**
 * The duration of a copy in milliseconds: the service's own duration when it is usable, else the
 * end of the last segment when that is usable, else 0.
 */
internal fun sealedCopyDurationMs(durationSeconds: Double?, segments: List<TranscriptionSegment>): Long =
    usableMs(durationSeconds) ?: usableMs(segments.lastOrNull()?.end) ?: 0L

/** [seconds] rounded to milliseconds, or null when it is missing, negative, not finite or too large. */
private fun usableMs(seconds: Double?): Long? {
    if (seconds == null || !seconds.isFinite() || seconds < 0.0) return null
    val ms: Long = Math.round(seconds * 1000.0)
    return if (ms > MAX_COPY_DURATION_MS) null else ms
}

private fun withoutLoneSurrogates(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
            out.append(c).append(text[i + 1])
            i += 2
        } else {
            out.append(if (c.isSurrogate()) '\uFFFD' else c)
            i += 1
        }
    }
    return out.toString()
}
