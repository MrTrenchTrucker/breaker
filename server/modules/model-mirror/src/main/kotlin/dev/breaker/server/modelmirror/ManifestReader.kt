package dev.breaker.server.modelmirror

import dev.breaker.server.modelmirror.upstream.JsonReader
import dev.breaker.server.modelmirror.upstream.JsonRefused

/** Reads back what [ManifestWriter] wrote, after a restart of the process. */
internal object ManifestReader {
    private val SHA256 = Regex("[0-9a-f]{64}")

    /** The manifest in [bytes], or null when they are not one this module can have written. */
    fun read(bytes: ByteArray): Manifest? =
        try {
            manifest(JsonReader.parse(bytes))
        } catch (_: JsonRefused) {
            null
        }

    private fun manifest(value: Any?): Manifest? {
        val members = value as? Map<*, *> ?: return null
        if (members["format"] != ManifestWriter.FORMAT) return null
        val models = (members["models"] as? List<*> ?: return null).map { copy(it) ?: return null }
        val fetching = (members["fetching"] as? List<*> ?: return null).map { fetching(it) ?: return null }
        if (models.distinctBy { it.archiveName }.size != models.size) return null
        return Manifest(members["generated_at"] as? String ?: return null, models, fetching)
    }

    private fun copy(value: Any?): PublishedCopy? {
        val members = value as? Map<*, *> ?: return null
        val sha256 = sha256(members["sha256"]) ?: return null
        val previous = members["previous_sha256"]
        if (previous != null && sha256(previous) == null) return null
        if (members["path"] != ManifestWriter.PATH_PREFIX + sha256) return null
        return PublishedCopy(
            archiveName = members["archive_name"] as? String ?: return null,
            sha256 = sha256,
            sizeBytes = (members["size_bytes"] as? Long)?.takeIf { it > 0 } ?: return null,
            previousSha256 = previous as String?,
            digestSource = DigestSource.entries.firstOrNull { it.text == members["digest_source"] } ?: return null,
            upstreamRelease = members["upstream_release"] as? String ?: return null,
            upstreamAssetId = members["upstream_asset_id"] as? Long ?: return null,
            upstreamUpdatedAt = members["upstream_updated_at"] as? String ?: return null,
            fetchedAt = members["fetched_at"] as? String ?: return null,
        )
    }

    private fun fetching(value: Any?): FetchingItem? {
        val members = value as? Map<*, *> ?: return null
        return FetchingItem(
            archiveName = members["archive_name"] as? String ?: return null,
            startedAt = members["started_at"] as? String ?: return null,
        )
    }

    // The value becomes a file name under archives/, so nothing but 64 hex digits passes.
    private fun sha256(value: Any?): String? = (value as? String)?.takeIf { SHA256.matches(it) }
}
