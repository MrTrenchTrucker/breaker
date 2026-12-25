package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SSLException

/**
 * The real network implementation of [ModelFetcher].
 *
 * It is plain blocking code: one request at a time, every address checked against
 * [DownloadLimits], every body copied with a size cap into a file under the staging
 * directory. It never hashes and never trusts what it fetched; the installer's
 * digest check is the judge of the bytes.
 *
 * Two rules, chosen once per fetch by the first address. An address on the origin [endpoint]
 * names at that moment follows the server rule: plain http when that is the server's own
 * scheme, and no redirect at all. Every other address follows the GitHub rule: https on the
 * listed hosts, redirects followed by hand. Neither sends a credential or a cookie.
 *
 * Failure contract, matching the port: a network problem comes back as
 * [ModelFetcher.Result.Failed] with a short reason that never carries an
 * address, path or query, and a source that takes no more requests as
 * [ModelFetcher.Result.Busy]. Only a problem writing to the staging directory is
 * thrown, as an [IOException], after the partial file has been deleted. A failed
 * free-space check is thrown as a [NoSpaceException], which is an [IOException], and it
 * keeps the partial so a later fetch can resume it instead of losing what is already there.
 *
 * Resume: a download that breaks off on the network (a read error, a stall, a
 * timeout, a cancel, a body that ends early) keeps `<id>.download` and its sidecar
 * (see [ResumeState]) when the first reply carried a validator and a length. The
 * next fetch of the same id sends `Range` and `If-Range` on every hop. A 206 whose
 * Content-Range continues the partial exactly is appended; a 200 starts again from
 * zero; a busy source keeps the partial; any other reply deletes the partial and fails.
 * Every other failure deletes the partial and its sidecar. The total-time limit counts per fetch call.
 *
 * The stop signal (the constructor's [cancelled], or a call's own flag through the
 * four-argument form) is polled before every request and once per chunk of a body.
 * A read that is already blocked in the socket ends at the read timeout. A body
 * that brings no byte for [DownloadLimits.stallTimeoutMillis] is Failed("stalled")
 * even while it is still inside the total time.
 *
 * The progress callback of the three-argument fetchModel is not guarded here.
 * A RuntimeException thrown by it is caught by the generic handler in fetchTo
 * and comes back as Failed("unexpected"). ModelInstaller guards the callback,
 * so on the install path the download goes on instead.
 */
class HttpModelFetcher internal constructor(
    private val endpoint: ServerModelEndpoint,
    private val limits: DownloadLimits,
    private val cancelled: () -> Boolean,
    private val opener: HttpOpener,
    private val elapsedMillis: () -> Long,
    private val nowMillis: () -> Long,
    private val openOutput: (File) -> OutputStream,
    private val usableSpace: (File) -> Long,
    private val openAppend: (File) -> OutputStream = { FileOutputStream(it, true) },
) : ModelFetcher {

    constructor(
        endpoint: ServerModelEndpoint,
        limits: DownloadLimits = DownloadLimits(),
        cancelled: () -> Boolean = { false },
    ) : this(
        endpoint,
        limits,
        cancelled,
        JdkHttpOpener(),
        { System.nanoTime() / 1_000_000L },
        { System.currentTimeMillis() },
        { FileOutputStream(it) },
        { it.usableSpace },
    )

    override fun fetchModel(entry: ModelEntry, stagingDir: File): ModelFetcher.Result =
        fetchModel(entry, stagingDir, NO_PROGRESS)

    override fun fetchModel(
        entry: ModelEntry,
        stagingDir: File,
        onProgress: (received: Long, total: Long) -> Unit,
    ): ModelFetcher.Result = fetchModel(entry, stagingDir, onProgress, { false })

    /** The four-argument form also stops on its own [cancelled] flag, beside the constructor's signal. */
    override fun fetchModel(
        entry: ModelEntry,
        stagingDir: File,
        onProgress: (received: Long, total: Long) -> Unit,
        cancelled: () -> Boolean,
    ): ModelFetcher.Result {
        if (!LocalModelStore.isSafeName(entry.id)) return ModelFetcher.Result.Failed("model id not allowed")
        val target = File(stagingDir, entry.id + DOWNLOAD_SUFFIX)
        val stop = { this.cancelled() || cancelled() }
        val download = Download(target, limits.modelCapBytes(entry), entry.sizeBytes, ResumeState.plan(target, entry.sizeBytes))
        return fetchTo(entry.url, download, stagingDir, onProgress, stop)
    }

    /** One fetch call: the partial, its bounds, and whether it may be continued later. */
    private class Download(val target: File, val capBytes: Long, val pinnedBytes: Long, val plan: ResumePlan?) {
        /** True while the partial on disk and its sidecar may be continued by a later fetch. */
        var resumable: Boolean = plan != null

        /** True when the fetch ended on a network break-off or a busy source; both keep a resumable partial. */
        var brokeOff: Boolean = false

        /** True when the free-space check refused the fetch; that path keeps the partial for a later resume. */
        var spaceRefused: Boolean = false
    }

    /**
     * Fetch [startUrl] into the download's target. The partial file and its sidecar are
     * deleted on every path except a complete download, a resumable break-off, and a refused
     * free-space check (which keeps the partial for a later resume).
     */
    private fun fetchTo(
        startUrl: String,
        download: Download,
        stagingDir: File,
        onProgress: (received: Long, total: Long) -> Unit,
        stop: () -> Boolean,
    ): ModelFetcher.Result {
        val startedAt = elapsedMillis()
        if (download.plan == null) ResumeState.discard(download.target)
        var completed = false
        try {
            val result = transfer(startUrl, download, stagingDir, startedAt, onProgress, stop)
            if (result is ModelFetcher.Result.Fetched) completed = true
            return result
        } catch (e: StagingWriteException) {
            throw e.failure
        } catch (e: SSLException) {
            download.brokeOff = true
            return ModelFetcher.Result.Failed("tls")
        } catch (e: SocketTimeoutException) {
            download.brokeOff = true
            return ModelFetcher.Result.Failed("timed out")
        } catch (e: IOException) {
            download.brokeOff = true
            return ModelFetcher.Result.Failed("network: " + e.javaClass.simpleName)
        } catch (e: Exception) {
            return ModelFetcher.Result.Failed("unexpected")
        } finally {
            if (completed) {
                ResumeState.dropMeta(download.target)
            } else if (!(download.brokeOff && download.resumable) && !download.spaceRefused) {
                ResumeState.discard(download.target)
            }
        }
    }

    /** The redirect loop. One request per pass; the reply is closed on every pass. */
    private fun transfer(
        startUrl: String,
        download: Download,
        stagingDir: File,
        startedAt: Long,
        onProgress: (received: Long, total: Long) -> Unit,
        stop: () -> Boolean,
    ): ModelFetcher.Result {
        var current: URI = parseAddress(startUrl) ?: return ModelFetcher.Result.Failed("address refused: invalid")
        val plan = download.plan
        val headers = if (plan == null) REQUEST_HEADERS else REQUEST_HEADERS + mapOf(
            RANGE_HEADER to "bytes=" + plan.haveBytes + "-",
            IF_RANGE_HEADER to plan.meta.validator,
        )
        val onServer = limits.isServerAddress(current, endpoint.origin())
        var hop = 0
        while (true) {
            if (stop()) return brokeOff(download, "cancelled")
            if (elapsedMillis() - startedAt > limits.totalTimeoutMillis) return brokeOff(download, "timed out")
            if (!onServer && !limits.isAllowed(current, hop)) return ModelFetcher.Result.Failed(refusedReason(current, hop))
            val reply = opener.open(current.toString(), headers, limits.connectTimeoutMillis, limits.readTimeoutMillis)
            try {
                if (onServer && reply.status in 300..399) return ModelFetcher.Result.Failed("redirect refused")
                val waitMinutes = busyMinutes(reply, onServer, hop, nowMillis)
                if (waitMinutes != null) {
                    download.brokeOff = true
                    return ModelFetcher.Result.Busy(waitMinutes)
                }
                if (REDIRECT_STATUSES.contains(reply.status)) {
                    val location = reply.location
                    if (location == null) return ModelFetcher.Result.Failed("redirect without location")
                    hop += 1
                    if (hop > limits.maxRedirects) return ModelFetcher.Result.Failed("too many redirects")
                    val next = resolveAddress(current, location)
                    if (next == null) return ModelFetcher.Result.Failed("redirect refused: invalid")
                    current = next
                    continue
                }
                return readReply(reply, download, stagingDir, startedAt, onProgress, stop)
            } finally {
                closeQuietly(reply)
            }
        }
    }

    /** Check one final reply and copy its body into the target, appending when it continues the partial. */
    private fun readReply(
        reply: HttpReply,
        download: Download,
        stagingDir: File,
        startedAt: Long,
        onProgress: (received: Long, total: Long) -> Unit,
        stop: () -> Boolean,
    ): ModelFetcher.Result {
        val plan = download.plan
        val resuming = plan != null && reply.status == 206
        if (!resuming && reply.status != 200) return ModelFetcher.Result.Failed("http " + reply.status)
        val contentType = reply.contentType
        if (contentType?.trimStart()?.startsWith(JSON_TYPE, ignoreCase = true) == true) {
            return ModelFetcher.Result.Failed("unexpected content type")
        }
        if (plan != null && resuming && !ResumeState.continues(reply, plan, download.pinnedBytes)) {
            return ModelFetcher.Result.Failed("resume refused")
        }
        val startAt = if (plan != null && resuming) plan.haveBytes else 0L
        val fullSize = if (plan != null && resuming) plan.meta.totalBytes else reply.contentLength
        if (fullSize > download.capBytes) return ModelFetcher.Result.Failed("too large")
        val needBytes = if (fullSize >= 0L) fullSize - startAt else download.capBytes
        if (usableSpace(stagingDir) < needBytes) {
            download.spaceRefused = true
            throw StagingWriteException(NoSpaceException())
        }
        val output = if (resuming) openStaging(download.target, openAppend) else startFresh(reply, download)
        try {
            var total = startAt
            var reported = startAt
            // The moment bytes last arrived. A read that comes back empty advances the
            // clock without moving this, so a long empty gap is caught as a stall.
            var lastProgress = elapsedMillis()
            val buffer = ByteArray(CHUNK_BYTES)
            while (true) {
                if (stop()) return brokeOff(download, "cancelled")
                val now = elapsedMillis()
                if (now - startedAt > limits.totalTimeoutMillis) return brokeOff(download, "timed out")
                if (now - lastProgress > limits.stallTimeoutMillis) return brokeOff(download, "stalled")
                val count = reply.body.read(buffer)
                if (count < 0) break
                total += count
                if (count > 0) lastProgress = elapsedMillis()
                if (total > download.capBytes) return ModelFetcher.Result.Failed("too large")
                writeChunk(output, buffer, count)
                if (total - reported >= limits.progressStepBytes) {
                    reported = total
                    onProgress(total, fullSize)
                }
            }
            finishOutput(output)
            if (fullSize >= 0L && total != fullSize) return brokeOff(download, "truncated")
            if (total == 0L) return ModelFetcher.Result.Failed("empty")
            if (total != reported) onProgress(total, fullSize)
            return ModelFetcher.Result.Fetched(download.target)
        } finally {
            closeQuietly(output)
        }
    }

    /**
     * Start the target from zero for a 200: the old sidecar goes first, then the file is truncated,
     * and only then is a new sidecar written, so a sidecar never describes bytes of another reply.
     */
    private fun startFresh(reply: HttpReply, download: Download): OutputStream {
        download.resumable = false
        ResumeState.dropMeta(download.target)
        val output = openStaging(download.target, openOutput)
        val validator = ResumeState.validatorOf(reply)
        val length = reply.contentLength
        val pinned = download.pinnedBytes
        if (validator != null && length > 0L && (pinned <= 0L || length == pinned)) {
            download.resumable = ResumeState.write(download.target, ResumeMeta(validator, length))
        }
        return output
    }

    private fun brokeOff(download: Download, reason: String): ModelFetcher.Result {
        download.brokeOff = true
        return ModelFetcher.Result.Failed(reason)
    }

    private companion object {
        const val CHUNK_BYTES = 64 * 1024
        const val JSON_TYPE = "application/json"
        const val RANGE_HEADER = "Range"
        const val IF_RANGE_HEADER = "If-Range"
        val NO_PROGRESS: (Long, Long) -> Unit = { _, _ -> }
        val REDIRECT_STATUSES: Set<Int> = setOf(301, 302, 303, 307, 308)
        val REQUEST_HEADERS: Map<String, String> = mapOf(
            "Accept" to "application/octet-stream",
            "Accept-Encoding" to "identity",
            "User-Agent" to "dictation-model-fetcher",
        )
    }
}
