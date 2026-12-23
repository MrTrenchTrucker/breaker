package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.jobs.QueueCap
import io.ktor.http.HttpStatusCode

/** The default total request-body cap: the upload cap plus 1 MiB of headroom for the other parts. */
internal const val MAX_REQUEST_BODY_BYTES_DEFAULT: Long = MAX_AUDIO_BYTES + 1024L * 1024L

/**
 * The Retry-After of a full queue, in whole seconds: time for the worker to finish some jobs, short
 * enough for a person who is waiting. It is a chosen value, not a measured one. It stays inside the
 * 1 to 3600 that the phone reads.
 */
internal const val QUEUE_FULL_RETRY_AFTER_SECONDS: Int = 30

/** An upload refused before its body is read: the status and the error word. */
internal class HeaderRefusal(val status: HttpStatusCode, val error: String)

private fun lengthRequired() = HeaderRefusal(HttpStatusCode.LengthRequired, "length_required")

/**
 * Checks the framing headers of an upload; null means the body may be read. [lengths] and
 * [encodings] are every value of Content-Length and Transfer-Encoding. A Transfer-Encoding is not
 * taken on this route, whatever else is declared, and no Content-Length is the same 411. The length
 * must be one value made of ASCII digits that fits a Long, else 400; above [maxBytes] it is 413.
 */
internal fun uploadHeaderRefusal(lengths: List<String>, encodings: List<String>, maxBytes: Long): HeaderRefusal? {
    if (encodings.isNotEmpty() || lengths.isEmpty()) return lengthRequired()
    val declared = lengths.singleOrNull()
        ?.takeIf { text -> text.all { it in '0'..'9' } }
        ?.toLongOrNull()
        ?: return HeaderRefusal(HttpStatusCode.BadRequest, "bad_content_length")
    if (declared > maxBytes) return HeaderRefusal(HttpStatusCode.PayloadTooLarge, "payload_too_large")
    return null
}

/** A full server is 503; an account at its own cap is 429. */
internal fun queueFullStatus(cap: QueueCap): HttpStatusCode =
    if (cap == QueueCap.TOTAL) HttpStatusCode.ServiceUnavailable else HttpStatusCode.TooManyRequests
