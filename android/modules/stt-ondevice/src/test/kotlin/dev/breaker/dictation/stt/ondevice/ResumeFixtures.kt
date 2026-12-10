package dev.breaker.dictation.stt.ondevice

import java.io.File
import java.io.IOException

/*
 * Fixtures for the resume tests: a body that serves real bytes and then breaks, the names of the
 * partial and its sidecar, and a way to seed both by hand. Nothing here opens a socket or waits.
 */

internal const val TEST_ETAG = "\"asset-v1\""
internal const val TEST_LAST_MODIFIED = "Tue, 01 Dec 2026 10:00:00 GMT"

/** The first [breakAt] bytes of [bytes], at most [chunk] per read, then every read throws [error]. */
internal class BreakingStream(
    private val bytes: ByteArray,
    private val breakAt: Int,
    private val chunk: Int = Int.MAX_VALUE,
    private val error: IOException = IOException("connection reset"),
) : ProbeStream() {
    private var pos = 0

    override fun fill(b: ByteArray, off: Int, len: Int): Int {
        if (pos >= breakAt) throw error
        val n = minOf(len, chunk, breakAt - pos)
        System.arraycopy(bytes, pos, b, off, n)
        pos += n
        return n
    }
}

/** The partial download of [id] in [staging]. */
internal fun partialOf(staging: File, id: String = "tiny"): File = File(staging, "$id.download")

/** The resume sidecar of [id] in [staging]. */
internal fun metaOf(staging: File, id: String = "tiny"): File = File(staging, "$id.download.meta")

/** Write the partial of [id] (the given bytes) and a sidecar naming [validator] and [total]. */
internal fun seedPartial(staging: File, prefix: ByteArray, total: Long, validator: String = TEST_ETAG, id: String = "tiny") {
    staging.mkdirs()
    partialOf(staging, id).writeBytes(prefix)
    metaOf(staging, id).writeText("validator=$validator\ntotal=$total\n")
}

/** A 200 for the whole of [bytes] that breaks after [breakAt] bytes, with an ETag unless told otherwise. */
internal fun breakingOk(bytes: ByteArray, breakAt: Int, etag: String? = TEST_ETAG, lastModified: String? = null): HttpReply =
    reply(200, BreakingStream(bytes, breakAt), contentLength = bytes.size.toLong(), etag = etag, lastModified = lastModified)

/** A 206 carrying [bytes] from [from] to the end, with the Content-Range a correct server sends unless [range] says otherwise. */
internal fun partialReply(bytes: ByteArray, from: Int, range: String? = "bytes $from-${bytes.size - 1}/${bytes.size}"): HttpReply =
    reply(206, BytesStream(bytes.copyOfRange(from, bytes.size)), contentLength = (bytes.size - from).toLong(), contentRange = range, etag = TEST_ETAG)

/** The header [name] of a seen request, looked up without regard to case. */
internal fun SeenRequest.header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
