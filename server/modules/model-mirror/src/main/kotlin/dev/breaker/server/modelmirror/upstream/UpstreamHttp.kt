package dev.breaker.server.modelmirror.upstream

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.time.Duration

/** One GET to the upstream. The seam that keeps the network out of the lister and the download. */
internal fun interface UpstreamHttp {
    /** The answer, whatever its status is; no redirect is followed. An [IOException] when no answer comes. */
    fun get(request: UpstreamRequest): UpstreamAnswer
}

/**
 * What is asked. [readTimeout] is the longest wait for the next bytes, not for the whole answer.
 *
 * The address of a download is signed: whoever has it may fetch the file. So it is no part of the text of a request.
 */
internal data class UpstreamRequest(
    val url: String,
    val headers: Map<String, String>,
    val connectTimeout: Duration,
    val readTimeout: Duration,
) {
    override fun toString(): String = "UpstreamRequest"
}

/** The answer to one GET. The names in [headers] are in lower case. Closing it drops the connection. */
internal class UpstreamAnswer(val status: Int, val headers: Map<String, String>, val body: InputStream) : Closeable {
    /** The body length the answer declares, or null when it declares none. */
    val declaredLength: Long? get() = headers["content-length"]?.trim()?.toLongOrNull()

    override fun close() = body.close()

    /** Runs [use] and closes the answer. A failure to close changes nothing that was read, so it is dropped. */
    inline fun <T> reading(use: (UpstreamAnswer) -> T): T =
        try {
            use(this)
        } finally {
            try {
                close()
            } catch (_: IOException) {
            }
        }
}

/**
 * The real client, on the platform's [HttpURLConnection]: java.net.http has no limit for a single read of a body, and
 * a download needs one. It uses no proxy, and it adds no header of its own but the two of the connection. (Turning
 * `useCaches` off would add two more. There is no cache to turn off: the platform has none unless one is installed.)
 */
internal class JdkUpstreamHttp : UpstreamHttp {
    override fun get(request: UpstreamRequest): UpstreamAnswer {
        val connection = prepared(request)
        try {
            val status = connection.responseCode
            if (status < 0) throw IOException("no http answer")
            val source = if (status < 400) connection.inputStream else connection.errorStream
            val headers = connection.headerFields.entries
                .filter { (name, values) -> name != null && values.isNotEmpty() }
                .associate { (name, values) -> name.lowercase() to values.first() }
            val body = WholeBody(source ?: ByteArrayInputStream(ByteArray(0)), connection)
            return UpstreamAnswer(status, headers, body)
        } catch (failure: IOException) {
            connection.disconnect()
            throw failure
        }
    }

    /** The connection as it will be used, not opened yet. */
    internal fun prepared(request: UpstreamRequest): HttpURLConnection {
        val connection = URI(request.url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = Math.toIntExact(request.connectTimeout.toMillis())
        connection.readTimeout = Math.toIntExact(request.readTimeout.toMillis())
        request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }
}

/**
 * The body of one answer. A connection that breaks can look like the end of the body, so an end before the declared
 * length is an [IOException] here.
 */
private class WholeBody(source: InputStream, private val connection: HttpURLConnection) : FilterInputStream(source) {
    private val declared = connection.contentLengthLong
    private var count = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val got = super.read(buffer, offset, length)
        if (got > 0) count += got
        if (got < 0 && count < declared) throw IOException("the body ended early")
        return got
    }

    override fun close() {
        try {
            super.close()
        } finally {
            connection.disconnect()
        }
    }
}
