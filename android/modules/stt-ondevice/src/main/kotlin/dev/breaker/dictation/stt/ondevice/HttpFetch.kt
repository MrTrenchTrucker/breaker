package dev.breaker.dictation.stt.ondevice

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL

/**
 * Opens one HTTP GET and hands back the reply.
 *
 * This is the seam that keeps the platform's network stack out of the
 * fetcher's logic: everything above it can be exercised with a scripted
 * implementation, and [JdkHttpOpener] is the only code in this module that
 * opens a connection.
 */
internal fun interface HttpOpener {
    /**
     * One GET, no redirect following, never throws for a non-2xx status;
     * throws [IOException] for a connection problem.
     */
    fun open(
        url: String,
        headers: Map<String, String>,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int,
    ): HttpReply
}

/**
 * One reply to a GET. [contentLength] is -1 when the length is unknown.
 * [contentRange], [etag] and [lastModified] are the raw header values, or null
 * when the reply had none; the fetcher uses them to resume a broken download.
 * [retryAfter], [rateLimitRemaining] and [rateLimitReset] are raw header values too; they say how
 * long a source that takes no more requests wants the phone to wait.
 *
 * Closing the reply closes the body, and with it the connection behind it.
 */
internal class HttpReply(
    val status: Int,
    val location: String?,
    val contentType: String?,
    val contentLength: Long,
    val body: InputStream,
    val contentRange: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val retryAfter: String? = null,
    val rateLimitRemaining: String? = null,
    val rateLimitReset: String? = null,
) : Closeable {
    override fun close() {
        body.close()
    }
}

/**
 * The real opener, built on the platform's [HttpURLConnection].
 *
 * It never follows a redirect, never uses a cache, and sends exactly the
 * headers it is given. For a status outside 2xx it reads the error stream, so
 * closing the reply releases the connection.
 */
internal class JdkHttpOpener : HttpOpener {
    override fun open(
        url: String,
        headers: Map<String, String>,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int,
    ): HttpReply {
        val opened = URL(url).openConnection()
        if (opened !is HttpURLConnection) {
            throw IOException("not an http connection")
        }
        val connection: HttpURLConnection = opened
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.requestMethod = "GET"
        connection.doInput = true
        connection.connectTimeout = connectTimeoutMillis
        connection.readTimeout = readTimeoutMillis
        for ((name, value) in headers) {
            connection.setRequestProperty(name, value)
        }
        try {
            val status = connection.responseCode
            val source = bodyOf(connection, status)
            return HttpReply(
                status = status,
                location = connection.getHeaderField("Location"),
                contentType = connection.contentType,
                contentLength = connection.contentLengthLong,
                body = ConnectionBody(source, connection),
                contentRange = connection.getHeaderField("Content-Range"),
                etag = connection.getHeaderField("ETag"),
                lastModified = connection.getHeaderField("Last-Modified"),
                retryAfter = connection.getHeaderField("Retry-After"),
                rateLimitRemaining = connection.getHeaderField("X-RateLimit-Remaining"),
                rateLimitReset = connection.getHeaderField("X-RateLimit-Reset"),
            )
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
    }

    private fun bodyOf(connection: HttpURLConnection, status: Int): InputStream {
        if (status in 200..299) {
            return connection.inputStream
        }
        val errors = connection.errorStream
        if (errors == null) {
            return ByteArrayInputStream(ByteArray(0))
        }
        return errors
    }
}

/** A body whose close also drops the connection it came from. */
private class ConnectionBody(
    source: InputStream,
    private val connection: HttpURLConnection,
) : FilterInputStream(source) {
    override fun close() {
        try {
            super.close()
        } finally {
            connection.disconnect()
        }
    }
}

/** [address] as a URI, or null when it does not parse. */
internal fun parseAddress(address: String): URI? {
    try {
        return URI(address)
    } catch (e: URISyntaxException) {
        return null
    }
}

/** [location] resolved against [base], or null when it does not resolve. */
internal fun resolveAddress(base: URI, location: String): URI? {
    try {
        return base.resolve(location)
    } catch (e: IllegalArgumentException) {
        return null
    }
}

/** The short reason for a refused address: the host alone, never a path or query. */
internal fun refusedReason(address: URI, hop: Int): String {
    val host = address.host
    val label = if (host == null) "none" else host.lowercase()
    if (hop == 0) return "address refused: " + label
    return "redirect refused: " + label
}

/**
 * The minutes to wait when [reply] comes from a source that takes no more requests, else null: a 429 of the
 * user's own server, and a 403 or 429 of GitHub's first hop. A 403 of the asset host is not one, because it
 * says that the signed address of the redirect is refused.
 */
internal fun busyMinutes(reply: HttpReply, onServer: Boolean, hop: Int, nowMillis: () -> Long): Int? = when {
    onServer -> if (reply.status == 429) serverWaitMinutes(reply) else null
    hop == 0 && (reply.status == 403 || reply.status == 429) -> gitHubWaitMinutes(reply, nowMillis())
    else -> null
}

/** The longest wait ever told, and the wait when GitHub names no usable time: its own window is one hour. */
private const val LONGEST_WAIT_MINUTES = 60

private const val SECONDS_PER_MINUTE = 60L

/**
 * Whole minutes until GitHub takes requests again, for a 403 or 429 [reply] read at [nowMillis] (epoch
 * milliseconds): the time to `X-RateLimit-Reset` (epoch seconds) when `X-RateLimit-Remaining` is 0,
 * else the seconds of `Retry-After`, else one hour. A header that is no whole number counts as absent.
 */
internal fun gitHubWaitMinutes(reply: HttpReply, nowMillis: Long): Int {
    val reset = wholeNumber(reply.rateLimitReset)
    if (reset != null && wholeNumber(reply.rateLimitRemaining) == 0L) {
        return minutesOf(reset - Math.floorDiv(nowMillis, 1000L))
    }
    val seconds = wholeNumber(reply.retryAfter) ?: return LONGEST_WAIT_MINUTES
    return minutesOf(seconds)
}

/** Whole minutes the user's own server asks for with a 429 [reply]: its `Retry-After`, or 1 when there is no whole number. */
internal fun serverWaitMinutes(reply: HttpReply): Int = minutesOf(wholeNumber(reply.retryAfter) ?: 0L)

/** [seconds] as whole minutes, rounded up, at least 1 and at most [LONGEST_WAIT_MINUTES]; a phone clock that is wrong tells no absurd wait. */
private fun minutesOf(seconds: Long): Int {
    if (seconds <= SECONDS_PER_MINUTE) return 1
    return ((seconds - 1L) / SECONDS_PER_MINUTE + 1L).coerceAtMost(LONGEST_WAIT_MINUTES.toLong()).toInt()
}

/** The digits of [header] as a number; null for anything else, a sign or a date included. */
private fun wholeNumber(header: String?): Long? {
    val text = header?.trim() ?: return null
    if (!text.all { it in '0'..'9' }) return null
    return text.toLongOrNull()
}

internal fun closeQuietly(reply: HttpReply) {
    try {
        reply.close()
    } catch (e: IOException) {
        // A failed close cannot change what was already read.
    }
}

internal fun closeQuietly(output: OutputStream) {
    try {
        output.close()
    } catch (e: IOException) {
        // Closing again after a finished or failed write adds nothing.
    }
}

/** A problem on the staging side, carried past the network-side mapping of the fetcher. */
internal class StagingWriteException(val failure: IOException) : Exception()

/** Open [target] with [open]; a failure is a [StagingWriteException]. */
internal fun openStaging(target: File, open: (File) -> OutputStream): OutputStream {
    try {
        return open(target)
    } catch (e: IOException) {
        throw StagingWriteException(e)
    }
}

/** Write the first [count] bytes of [buffer]; a failure is a [StagingWriteException]. */
internal fun writeChunk(output: OutputStream, buffer: ByteArray, count: Int) {
    try {
        output.write(buffer, 0, count)
    } catch (e: IOException) {
        throw StagingWriteException(e)
    }
}

/** Flush and close a complete staged file; a failure is a [StagingWriteException]. */
internal fun finishOutput(output: OutputStream) {
    try {
        output.flush()
        output.close()
    } catch (e: IOException) {
        throw StagingWriteException(e)
    }
}
