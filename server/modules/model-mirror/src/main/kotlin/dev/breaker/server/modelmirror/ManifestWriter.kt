package dev.breaker.server.modelmirror

/**
 * Writes `manifest.json`: one JSON object on one line, ASCII only, with the members of the module card, section 5.
 * The three lists below are the member names in their order; phones read them through sync-api, so a change here
 * is a change of the phone's reader too.
 */
internal object ManifestWriter {
    const val FORMAT = 1L

    /** The largest manifest sync-api hands out. */
    const val MAX_BYTES = 65_536

    /** The route a phone downloads an archive from, without its sha256. */
    const val PATH_PREFIX = "/v1/models/files/"

    val MANIFEST_MEMBERS = listOf("format", "generated_at", "models", "fetching")

    val COPY_MEMBERS = listOf(
        "archive_name",
        "sha256",
        "size_bytes",
        "path",
        "previous_sha256",
        "digest_source",
        "upstream_release",
        "upstream_asset_id",
        "upstream_updated_at",
        "fetched_at",
    )

    val FETCHING_MEMBERS = listOf("archive_name", "started_at")

    /** The bytes of [manifest], both lists sorted by archive name; over [MAX_BYTES] it is an IllegalStateException. */
    fun bytes(manifest: Manifest): ByteArray {
        val text = objectOf(MANIFEST_MEMBERS) { name ->
            when (name) {
                "format" -> FORMAT.toString()
                "generated_at" -> quoted(manifest.generatedAt)
                "models" -> manifest.models.sortedBy { it.archiveName }.joinToString(",", "[", "]", transform = ::copy)
                "fetching" ->
                    manifest.fetching.sortedBy { it.archiveName }.joinToString(",", "[", "]", transform = ::fetching)
                else -> error("no value for the member $name")
            }
        }
        check(text.length <= MAX_BYTES) { "the manifest is over its size limit" }
        return text.toByteArray(Charsets.US_ASCII)
    }

    private fun copy(copy: PublishedCopy): String = objectOf(COPY_MEMBERS) { name ->
        when (name) {
            "archive_name" -> quoted(copy.archiveName)
            "sha256" -> quoted(copy.sha256)
            "size_bytes" -> copy.sizeBytes.toString()
            "path" -> quoted(PATH_PREFIX + copy.sha256)
            "previous_sha256" -> copy.previousSha256?.let(::quoted) ?: "null"
            "digest_source" -> quoted(copy.digestSource.text)
            "upstream_release" -> quoted(copy.upstreamRelease)
            "upstream_asset_id" -> copy.upstreamAssetId.toString()
            "upstream_updated_at" -> quoted(copy.upstreamUpdatedAt)
            "fetched_at" -> quoted(copy.fetchedAt)
            else -> error("no value for the member $name")
        }
    }

    private fun fetching(item: FetchingItem): String = objectOf(FETCHING_MEMBERS) { name ->
        when (name) {
            "archive_name" -> quoted(item.archiveName)
            "started_at" -> quoted(item.startedAt)
            else -> error("no value for the member $name")
        }
    }

    private fun objectOf(names: List<String>, value: (String) -> String): String =
        names.joinToString(",", "{", "}") { quoted(it) + ":" + value(it) }

    private fun quoted(text: String): String = buildString {
        append('"')
        for (c in text) {
            when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c.code in 0x20..0x7E -> append(c)
                else -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            }
        }
        append('"')
    }
}
