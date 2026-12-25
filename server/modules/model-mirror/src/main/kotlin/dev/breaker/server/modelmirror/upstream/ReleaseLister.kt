package dev.breaker.server.modelmirror.upstream

import dev.breaker.server.modelmirror.MirrorFailure
import dev.breaker.server.modelmirror.MirrorReason
import dev.breaker.server.modelmirror.UpstreamAsset
import java.io.IOException

/** The most pages of one release that are read. */
internal const val MAX_PAGES = 20

private const val PAGE_SIZE = 100

/** The most bytes of one answer that are read. The largest one of 2026-12-24 had 892,213. */
internal const val MAX_LISTING_BYTES = 4 * 1024 * 1024

private val LISTING_HEADERS = mapOf(
    "Accept" to "application/vnd.github+json",
    "X-GitHub-Api-Version" to "2022-11-28",
)

// The registry's own rule for a release name. A name inside it needs no escaping in an address.
private val RELEASE_NAME = Regex("[a-z0-9][a-z0-9._-]{0,63}")

/**
 * Lists the assets of one upstream release. The release object lists assets too, but not all of them, so it is only
 * asked for its id, and the assets are read page by page.
 */
internal class ReleaseLister(private val http: UpstreamHttp) {
    /**
     * Every asset of [release], each once, in the order GitHub gives them. A [MirrorFailure] when there is no whole
     * listing: a part of one could hide the archive that is looked for.
     */
    fun assets(release: String): List<UpstreamAsset> {
        // An entry without a release has nowhere to be looked up, so no request is made for it.
        if (!RELEASE_NAME.matches(release)) throw MirrorFailure(MirrorReason.UPSTREAM_NAME_MISSING)
        val id = releaseId(read("$RELEASES_URL/tags/$release"))
        val found = ArrayList<UpstreamAsset>()
        for (page in 1..MAX_PAGES) {
            val items = read("$RELEASES_URL/$id/assets?per_page=$PAGE_SIZE&page=$page") as? List<*> ?: badAnswer()
            items.mapTo(found) { asset(it) }
            // An upload between two calls can move an asset to the next page, where it would be listed again.
            if (items.size < PAGE_SIZE) return found.distinctBy { it.id }
        }
        badAnswer()
    }

    private fun read(url: String): Any? {
        val bytes = try {
            http.get(upstreamRequest(url, LISTING_HEADERS)).reading { body(it) }
        } catch (_: IOException) {
            throw MirrorFailure(MirrorReason.UPSTREAM_UNREACHABLE)
        }
        return try {
            JsonReader.parse(bytes)
        } catch (_: JsonRefused) {
            badAnswer()
        }
    }

    private fun body(answer: UpstreamAnswer): ByteArray {
        refuseRateLimit(answer.status)
        if (answer.status != 200) badAnswer()
        val bytes = answer.body.readNBytes(MAX_LISTING_BYTES + 1)
        if (bytes.size > MAX_LISTING_BYTES) badAnswer()
        return bytes
    }
}

/** GitHub says "too many requests" with either status. */
internal fun refuseRateLimit(status: Int) {
    if (status == 403 || status == 429) throw MirrorFailure(MirrorReason.UPSTREAM_RATE_LIMITED)
}

private fun badAnswer(): Nothing = throw MirrorFailure(MirrorReason.UPSTREAM_BAD_ANSWER)

private fun releaseId(answer: Any?): Long {
    val release = answer as? Map<*, *> ?: badAnswer()
    if (release["assets"] !is List<*>) badAnswer()
    return release.id()
}

private fun asset(item: Any?): UpstreamAsset {
    val members = item as? Map<*, *> ?: badAnswer()
    return UpstreamAsset(
        id = members.id(),
        name = members.text("name"),
        size = members["size"] as? Long ?: badAnswer(),
        digest = members["digest"]?.let { it as? String ?: badAnswer() },
        updatedAt = members.text("updated_at"),
        state = members.text("state"),
    )
}

private fun Map<*, *>.id(): Long = (this["id"] as? Long)?.takeIf { it > 0 } ?: badAnswer()

private fun Map<*, *>.text(name: String): String = this[name] as? String ?: badAnswer()
