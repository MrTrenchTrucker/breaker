package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.MirrorFailure
import dev.breaker.server.modelmirror.MirrorReason
import dev.breaker.server.modelmirror.UpstreamAsset
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

internal const val MAX_REDIRECTS = 5

/** The longest time for one whole download, so a body that trickles in ends too. */
internal val WHOLE_DOWNLOAD: Duration = Duration.ofHours(2)

private const val CHUNK_BYTES = 64 * 1024

private val REDIRECTS = setOf(301, 302, 303, 307, 308)

// Without this header the route answers with a description of the file and not with the file.
private val DOWNLOAD_HEADERS = mapOf("Accept" to "application/octet-stream")

/**
 * Downloads one asset into a file. It only moves bytes: whether they are the right ones is for the check after it.
 * [nanoTime] is the clock of [WHOLE_DOWNLOAD].
 */
internal class AssetDownload(private val http: UpstreamHttp, private val nanoTime: () -> Long = System::nanoTime) {
    /**
     * Writes the body of [asset] to [target], over whatever is there. On any failure [target] is deleted and a
     * [MirrorFailure] is thrown; the failure behind it is not attached, because its text can hold a signed address.
     */
    fun download(asset: UpstreamAsset, target: Path) {
        var whole = false
        try {
            transfer(asset, target)
            whole = true
        } catch (failure: MirrorFailure) {
            throw failure
        } catch (_: Exception) {
            failed()
        } finally {
            if (!whole) deleteQuietly(target)
        }
    }

    private fun transfer(asset: UpstreamAsset, target: Path) {
        val start = nanoTime()
        var address = URI("$RELEASES_URL/assets/${asset.id}")
        for (redirects in 0..MAX_REDIRECTS) {
            if (!isUpstreamAddress(address, redirects)) failed()
            refuseLate(start)
            val next = http.get(upstreamRequest(address.toString(), DOWNLOAD_HEADERS)).reading { answer ->
                if (answer.status in REDIRECTS) {
                    answer.headers["location"] ?: failed()
                } else {
                    write(answer, asset.size, target, start)
                    null
                }
            }
            if (next == null) return
            address = address.resolve(next)
        }
        failed()
    }

    private fun write(answer: UpstreamAnswer, size: Long, target: Path, start: Long) {
        refuseRateLimit(answer.status)
        if (answer.status != 200) failed()
        if ((answer.declaredLength ?: 0L) > size) failed()
        Files.newOutputStream(target).use { output ->
            val chunk = ByteArray(CHUNK_BYTES)
            var count = 0L
            while (true) {
                refuseLate(start)
                val got = answer.body.read(chunk)
                if (got < 0) return
                count += got
                if (count > size) failed()
                output.write(chunk, 0, got)
            }
        }
    }

    private fun refuseLate(start: Long) {
        if (nanoTime() - start > WHOLE_DOWNLOAD.toNanos()) failed()
    }
}

private fun failed(): Nothing = throw MirrorFailure(MirrorReason.DOWNLOAD_FAILED)

// A part that cannot be deleted now is swept at the next start; the download has failed either way.
private fun deleteQuietly(target: Path) {
    try {
        Files.deleteIfExists(target)
    } catch (_: IOException) {
    }
}
