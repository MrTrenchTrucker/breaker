package dev.breaker.server.syncapi.models

import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.auth.checkRateLimits
import dev.breaker.server.syncapi.auth.respondLimitBlock
import dev.breaker.server.syncapi.settings.ServerSettingsStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.utils.io.writeFully
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The most bytes of the model manifest that are served. A longer file counts as unreadable (503).
internal const val MODEL_MANIFEST_CAP: Int = 65_536

// How much of an archive is in memory at a time.
internal const val ARCHIVE_CHUNK_BYTES: Int = 65_536

// Requests in one window, per address and for all addresses together. Chosen, not measured.
internal const val MODELS_MANIFEST_PER_ADDRESS: Int = 30
internal const val MODELS_MANIFEST_GLOBAL: Int = 600
internal const val MODELS_FILE_PER_ADDRESS: Int = 6
internal const val MODELS_FILE_GLOBAL: Int = 60

private const val MODEL_NOT_FOUND_BODY: String = """{"error":"not_found"}"""
private const val MODELS_UNAVAILABLE_BODY: String = """{"error":"models_unavailable"}"""

private val SHA256_TEXT = Regex("[0-9a-f]{64}")
private val OPEN_RANGE = Regex("bytes=([0-9]+)-")

/**
 * The model copies this server keeps, for any phone, without a sign-in: the manifest and the archives by SHA-256.
 * An `Authorization` header is not looked at. Nothing under [modelsDir] is ever written here, and a folder that is
 * not there means "no copy" (404).
 */
internal fun Route.modelFilesRoute(
    modelsDir: String,
    counterStore: RateLimitCounterStore,
    settings: ServerSettingsStore,
    // The seams for the disk: a test passes its own to see which archives are looked for, opened and closed.
    lengthOf: (Path) -> Long? = ::regularFileLength,
    opener: (Path) -> SeekableByteChannel = ::openForReading,
) {
    val folder = Paths.get(modelsDir)
    get("/v1/models/manifest.json") {
        if (call.overModelLimit(counterStore, settings, "models-manifest", MODELS_MANIFEST_PER_ADDRESS, MODELS_MANIFEST_GLOBAL)) return@get
        when (val read = readModelManifest(folder.resolve("manifest.json"))) {
            is ModelManifestRead.Found -> {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondBytes(read.bytes, ContentType.Application.Json, HttpStatusCode.OK)
            }
            ModelManifestRead.Missing -> call.respondModelNotFound()
            ModelManifestRead.Unreadable ->
                call.respondText(MODELS_UNAVAILABLE_BODY, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
        }
    }
    get("/v1/models/files/{sha256}") {
        if (call.overModelLimit(counterStore, settings, "models-file", MODELS_FILE_PER_ADDRESS, MODELS_FILE_GLOBAL)) return@get
        // Only 64 hex digits ever become part of a file name, so no request can name a file outside the archives.
        // It is read from the path alone: a query value of the same name must not replace it.
        val sha256 = call.pathParameters["sha256"].orEmpty()
        val file = if (SHA256_TEXT.matches(sha256)) folder.resolve("archives").resolve("$sha256.tar.bz2") else null
        val length = file?.let { withContext(Dispatchers.IO) { lengthOf(it) } }
        if (file == null || length == null) call.respondModelNotFound() else call.respondArchive(sha256, length) { opener(file) }
    }
}

// The limit comes before the disk and before the path is looked at. These are public reads, so a limiter that cannot
// be checked lets the request go on.
private suspend fun ApplicationCall.overModelLimit(
    counterStore: RateLimitCounterStore,
    settings: ServerSettingsStore,
    route: String,
    perAddressCap: Int,
    globalCap: Int,
): Boolean {
    val block = checkRateLimits(this, counterStore, settings, route, perAddressCap, globalCap, failClosed = false) ?: return false
    respondLimitBlock(this, block)
    return true
}

private suspend fun ApplicationCall.respondModelNotFound() {
    respondText(MODEL_NOT_FOUND_BODY, ContentType.Application.Json, HttpStatusCode.NotFound)
}

private sealed class ModelManifestRead {
    class Found(val bytes: ByteArray) : ModelManifestRead()

    object Missing : ModelManifestRead()

    object Unreadable : ModelManifestRead()
}

private suspend fun readModelManifest(file: Path): ModelManifestRead = withContext(Dispatchers.IO) {
    try {
        // One byte more than the cap shows that the file is too long, without reading the rest of it.
        val bytes = Files.newInputStream(file).use { input -> input.readNBytes(MODEL_MANIFEST_CAP + 1) }
        if (bytes.size > MODEL_MANIFEST_CAP) ModelManifestRead.Unreadable else ModelManifestRead.Found(bytes)
    } catch (_: NoSuchFileException) {
        ModelManifestRead.Missing
    } catch (_: IOException) {
        ModelManifestRead.Unreadable
    }
}

/**
 * The length of [file], or null for everything that is not a regular file this server can read. A link is not followed,
 * because it can point out of the archives. The file is named after its content, so the length holds until it is sent.
 */
internal fun regularFileLength(file: Path): Long? =
    try {
        val kind = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (kind.isRegularFile && Files.isReadable(file)) kind.size() else null
    } catch (_: IOException) {
        null
    }

internal fun openForReading(file: Path): SeekableByteChannel =
    FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

private suspend fun ApplicationCall.respondArchive(sha256: String, length: Long, opener: () -> SeekableByteChannel) {
    val etag = "\"$sha256\""
    val start = rangeStart(request.headers.getAll(HttpHeaders.Range), request.headers[HttpHeaders.IfRange], etag)
    if (start != null && start >= length) {
        response.header(HttpHeaders.ContentRange, "bytes */$length")
        respond(HttpStatusCode.RequestedRangeNotSatisfiable)
        return
    }
    response.header(HttpHeaders.ETag, etag)
    response.header(HttpHeaders.CacheControl, "no-store")
    if (start != null) response.header(HttpHeaders.ContentRange, "bytes $start-${length - 1}/$length")
    val status = if (start == null) HttpStatusCode.OK else HttpStatusCode.PartialContent
    val from = start ?: 0L
    // The bytes can go out after this call has returned, so the writer opens the archive and closes it, and nothing else does.
    respondBytesWriter(contentType = ContentType.Application.OctetStream, status = status, contentLength = length - from) {
        withContext(Dispatchers.IO) {
            opener().use { archive -> copyArchive(archive, from, length) { chunk, count -> writeFully(chunk, 0, count) } }
        }
    }
}

/**
 * The first byte of `bytes=N-`, the one range form that is answered, or null for the whole file: no range, another
 * form, or an `If-Range` that names other content than [etag]. A number too long to hold is past every file.
 */
internal fun rangeStart(ranges: List<String>?, ifRange: String?, etag: String): Long? {
    if (ifRange != null && ifRange != etag) return null
    val match = OPEN_RANGE.matchEntire(ranges?.singleOrNull() ?: return null) ?: return null
    return match.groupValues[1].toLongOrNull() ?: Long.MAX_VALUE
}

/** Hands the bytes [from] until [length] of [archive] to [write], at most [ARCHIVE_CHUNK_BYTES] at a time. The reads block. */
internal suspend fun copyArchive(
    archive: SeekableByteChannel,
    from: Long,
    length: Long,
    write: suspend (ByteArray, Int) -> Unit,
) {
    val buffer = ByteBuffer.allocate(ARCHIVE_CHUNK_BYTES)
    archive.position(from)
    var left = length - from
    while (left > 0) {
        buffer.clear()
        if (left < ARCHIVE_CHUNK_BYTES) buffer.limit(left.toInt())
        val count = archive.read(buffer)
        // The length is already promised: a file that ends early must cut the connection, not end the answer.
        if (count < 0) throw EOFException("sync-api: a model archive ended early")
        write(buffer.array(), count)
        left -= count
    }
}
