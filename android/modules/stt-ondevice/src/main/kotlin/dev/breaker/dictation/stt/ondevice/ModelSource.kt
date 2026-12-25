package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.SocketTimeoutException

/** The address of the user's own server, handed in by the app. */
fun interface ServerModelEndpoint {
    /**
     * The configured server as `scheme://host[:port]`, with no path, query or user-info, or null when no
     * address is set. It is read again for every download and never kept.
     */
    fun origin(): String?
}

/** Why no source can give a model right now. The app shows one fixed sentence for each. */
enum class SourceReason {
    /** The registry does not offer this model for download. */
    NOT_HOSTED,

    /** The server is downloading the model at this moment; the phone waits for that copy. */
    SERVER_FETCHING,

    /** The server takes no more requests for now. */
    SERVER_BUSY,

    /** The server answered with something the phone cannot use. */
    SERVER_BAD_ANSWER,

    /** GitHub gave no answer. */
    GITHUB_UNREACHABLE,

    /** GitHub takes no more requests for now. */
    GITHUB_BUSY,

    /** GitHub has no finished file of that name in the release. */
    GITHUB_NOT_FOUND,

    /** GitHub publishes no digest for the file, and it is not the one the registry pins. */
    GITHUB_NO_CHECKSUM,

    /** The file is far bigger than the one the registry pins. */
    GITHUB_TOO_LARGE,

    /** GitHub answered with something the phone cannot use. */
    GITHUB_BAD_ANSWER,
}

/** What looking for the source of one model came to. */
sealed class SourceResult {
    /**
     * Download what [pin] names. [fellBack] is true when a server address is set but the model comes
     * from GitHub, because the server did not answer or has no copy.
     */
    data class Resolved(val pin: ResolvedPin, val fellBack: Boolean) : SourceResult()

    /**
     * Nothing can be downloaded now. [waitMinutes] is set only for [SourceReason.SERVER_BUSY] and
     * [SourceReason.GITHUB_BUSY].
     */
    data class Refused(val reason: SourceReason, val waitMinutes: Int? = null) : SourceResult()
}

/**
 * Finds where one model is downloaded from, and which bytes it must be.
 *
 * With a server address set, the server's own copy is used. With none, or a server that does not answer or
 * has no copy, the file is looked up on GitHub by its archive name. Upstream may upload a file again under
 * the same name, so neither the asset number nor the digest in the registry can name today's file.
 *
 * Every call asks again; nothing is kept. No request carries a sign-in, and none follows a redirect.
 */
class ModelSource internal constructor(
    private val endpoint: ServerModelEndpoint,
    private val opener: HttpOpener,
    private val nowMillis: () -> Long,
    // A second clock, because the time of day may jump while an answer is read.
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    constructor(endpoint: ServerModelEndpoint) : this(endpoint, JdkHttpOpener(), { System.currentTimeMillis() })

    /**
     * The source of [entry], or why there is none now. It blocks for one or two requests, so it must not
     * run on the main thread.
     */
    fun resolve(entry: ModelEntry): SourceResult {
        if (!entry.hosted) return SourceResult.Refused(SourceReason.NOT_HOSTED)
        val address = configuredAddress() ?: return fromGitHub(entry, fellBack = false)
        return fromServer(address, entry) ?: fromGitHub(entry, fellBack = true)
    }

    /** The server's own copy of [entry], or null for every other answer. Never asks GitHub. */
    internal fun serverPin(entry: ModelEntry): ResolvedPin? {
        if (!entry.hosted) return null
        val address = configuredAddress() ?: return null
        return (fromServer(address, entry) as? SourceResult.Resolved)?.pin
    }

    private fun configuredAddress(): String? {
        val address = try {
            endpoint.origin()
        } catch (_: Exception) {
            // Settings that cannot be read hold no address the phone could use.
            null
        }
        return address?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** What the server says about [entry]; null when the phone is to look on GitHub instead. */
    private fun fromServer(address: String, entry: ModelEntry): SourceResult? {
        val origin = originOf(address) ?: return null
        val answer = ask(origin + MANIFEST_PATH, SERVER_HEADERS, SERVER_CAP_BYTES) ?: return null
        val status = answer.reply.status
        if (status == 404 || status in 500..599) return null
        if (status == 429) return SourceResult.Refused(SourceReason.SERVER_BUSY, serverWaitMinutes(answer.reply))
        val served = answer.body?.let { ModelManifestJson.decode(it) }
            ?: return SourceResult.Refused(SourceReason.SERVER_BAD_ANSWER)
        // A copy that is there counts first: while a newer one is being fetched, the old one can still be had.
        val copy = served.models.firstOrNull { it.archiveName == entry.archiveName }
        if (copy != null) {
            val pin = ResolvedPin(origin + copy.path, copy.sha256, copy.sizeBytes, PinSource.SERVER)
            return SourceResult.Resolved(pin, fellBack = false)
        }
        // The phone waits here, so that phone and server end with the same copy.
        if (entry.archiveName in served.fetching) return SourceResult.Refused(SourceReason.SERVER_FETCHING)
        return null
    }

    private fun fromGitHub(entry: ModelEntry, fellBack: Boolean): SourceResult {
        // An entry that names no release has no place on GitHub to look in.
        if (entry.release.isBlank()) return SourceResult.Refused(SourceReason.GITHUB_NOT_FOUND)
        val answer = ask(GITHUB_REPO + "/releases/tags/" + entry.release, GITHUB_HEADERS, GITHUB_CAP_BYTES)
            ?: return SourceResult.Refused(SourceReason.GITHUB_UNREACHABLE)
        val status = answer.reply.status
        if (status == 403 || status == 429) {
            return SourceResult.Refused(SourceReason.GITHUB_BUSY, gitHubWaitMinutes(answer.reply, nowMillis()))
        }
        if (status == 404) return SourceResult.Refused(SourceReason.GITHUB_NOT_FOUND)
        val assets = answer.body?.let { GitHubReleaseJson.decode(it) }
            ?: return SourceResult.Refused(SourceReason.GITHUB_BAD_ANSWER)
        val named = assets.filter { it.name == entry.archiveName && it.state == "uploaded" }
        if (named.isEmpty()) return SourceResult.Refused(SourceReason.GITHUB_NOT_FOUND)
        val asset = named.singleOrNull() ?: return SourceResult.Refused(SourceReason.GITHUB_BAD_ANSWER)
        return pinOf(asset, entry, fellBack)
    }

    private fun pinOf(asset: GitHubAsset, entry: ModelEntry, fellBack: Boolean): SourceResult {
        if (asset.size < 1L) return SourceResult.Refused(SourceReason.GITHUB_BAD_ANSWER)
        // A ceiling, not a pin: a new upload may be larger, but not by any amount.
        if (asset.size > entry.sizeBytes * 5L / 4L) return SourceResult.Refused(SourceReason.GITHUB_TOO_LARGE)
        // With no digest from GitHub, only the very file the registry pins can be checked.
        val known = asset.id == entry.assetId && asset.size == entry.sizeBytes
        val sha256 = sha256Of(asset.digest) ?: entry.sha256.takeIf { known }
            ?: return SourceResult.Refused(SourceReason.GITHUB_NO_CHECKSUM)
        val pin = ResolvedPin(GITHUB_REPO + "/releases/assets/" + asset.id, sha256, asset.size, PinSource.GITHUB)
        return SourceResult.Resolved(pin, fellBack)
    }

    /** One finished answer. [body] is null unless the status is 200 and the body fits its cap. */
    private class Answer(val reply: HttpReply, val body: ByteArray?)

    /** One GET, or null when no whole answer came: no connection, a break, a timeout, or not HTTP at all. */
    private fun ask(url: String, headers: Map<String, String>, capBytes: Int): Answer? {
        val startedAt = elapsedMillis()
        try {
            val reply = opener.open(url, headers, CONNECT_TIMEOUT_MILLIS, READ_TIMEOUT_MILLIS)
            try {
                if (reply.status < 100) return null
                return Answer(reply, if (reply.status == 200) readBody(reply, capBytes, startedAt) else null)
            } finally {
                closeQuietly(reply)
            }
        } catch (_: Exception) {
            // The platform throws more than IOException for an address it cannot use. All of it means no answer.
            return null
        }
    }

    /** The whole body, or null when it is over [capBytes]. A body that ends early or takes too long is thrown. */
    private fun readBody(reply: HttpReply, capBytes: Int, startedAt: Long): ByteArray? {
        if (reply.contentLength > capBytes) return null
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(CHUNK_BYTES)
        while (true) {
            // The read timeout starts again with every byte, so a trickle needs a limit of its own.
            if (elapsedMillis() - startedAt > ANSWER_TIMEOUT_MILLIS) throw SocketTimeoutException()
            val count = reply.body.read(buffer)
            if (count < 0) break
            if (body.size() + count > capBytes) return null
            body.write(buffer, 0, count)
        }
        if (body.size() < reply.contentLength) throw EOFException()
        return body.toByteArray()
    }

    private companion object {
        const val MANIFEST_PATH = "/v1/models/manifest.json"
        const val GITHUB_REPO = "https://api.github.com/repos/k2-fsa/sherpa-onnx"
        const val SERVER_CAP_BYTES = 65_536
        const val GITHUB_CAP_BYTES = 2_097_152
        const val CONNECT_TIMEOUT_MILLIS = 15_000
        const val READ_TIMEOUT_MILLIS = 30_000
        const val ANSWER_TIMEOUT_MILLIS = 60_000L
        const val CHUNK_BYTES = 16 * 1024
        val SERVER_HEADERS: Map<String, String> = mapOf("Accept" to "application/json")
        val GITHUB_HEADERS: Map<String, String> = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to "breaker-app",
        )
    }
}

/**
 * The server's copy of [entry] when its digest differs from [installedDigest], else null. Null too when no
 * address is set or the server has no copy to give. Asks the server only, never GitHub. Blocks like
 * [ModelSource.resolve].
 */
fun ModelSource.newerOnServer(entry: ModelEntry, installedDigest: String): ResolvedPin? =
    serverPin(entry)?.takeIf { it.sha256 != installedDigest }

/** [address] cut to `scheme://host[:port]`, or null when it is no plain http or https address. */
private fun originOf(address: String): String? {
    val scheme = address.substringBefore("://", "")
    if (!isHttpsScheme(scheme) && scheme.lowercase() != "http") return null
    val authority = address.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
    if (authority.isEmpty() || authority.contains('@')) return null
    return "$scheme://$authority"
}

/** The digits of a digest GitHub publishes as `sha256:` and 64 hex digits, in lower case; null for anything else. */
private fun sha256Of(digest: String?): String? {
    if (digest == null || !digest.startsWith("sha256:")) return null
    return digest.removePrefix("sha256:").lowercase().takeIf { isSha256Hex(it) }
}
