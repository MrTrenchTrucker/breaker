package dev.breaker.dictation.stt.ondevice

/** One verified copy the server can hand out; [path] is the route that serves it. */
internal class ServedModel(val archiveName: String, val sha256: String, val sizeBytes: Long, val path: String)

/** What the server has: the copies it can hand out, and the archive names it is downloading right now. */
internal class ServedModels(val models: List<ServedModel>, val fetching: Set<String>)

/**
 * Reads the answer of `GET /v1/models/manifest.json`, strictly: one item that does not hold what it must
 * refuses the whole answer. Members not named here are ignored, so a field the server adds later does not
 * break an older phone.
 */
internal object ModelManifestJson {
    private const val FORMAT = 1L

    // The largest whole number every JSON reader keeps exact.
    private const val MAX_SIZE_BYTES = 1L shl 53

    private const val FILES_PATH = "/v1/models/files/"

    /** The manifest in [bytes], or null when it is not one the phone can use. */
    fun decode(bytes: ByteArray): ServedModels? {
        val root = StrictJson.readObject(bytes) ?: return null
        if (root["format"].asWholeNumber() != FORMAT) return null
        val listed = (root["models"] as? JsonValue.Items)?.items ?: return null
        val models = listed.map { modelOf(it) ?: return null }
        // Two copies under one name: nothing says which one is meant.
        if (models.distinctBy { it.archiveName }.size != models.size) return null
        val fetching = fetchingOf(root["fetching"]) ?: return null
        return ServedModels(models, fetching)
    }

    private fun modelOf(value: JsonValue): ServedModel? {
        val item = value as? JsonValue.Members ?: return null
        val name = item["archive_name"].asText() ?: return null
        if (name.isBlank() || name.contains('/')) return null
        val sha256 = item["sha256"].asText() ?: return null
        if (!isSha256Hex(sha256)) return null
        val sizeBytes = item["size_bytes"].asWholeNumber() ?: return null
        if (sizeBytes !in 1L..MAX_SIZE_BYTES) return null
        // The path is joined to the server's address, so only the one route it may name is accepted.
        val path = item["path"].asText() ?: return null
        if (path != FILES_PATH + sha256) return null
        return ServedModel(name, sha256, sizeBytes, path)
    }

    /** The archive names of the `fetching` list; a server that does not send the member downloads nothing. */
    private fun fetchingOf(value: JsonValue?): Set<String>? {
        if (value == null) return emptySet()
        val listed = (value as? JsonValue.Items)?.items ?: return null
        return listed.map { entry ->
            val item = entry as? JsonValue.Members ?: return null
            if (item["started_at"].asText() == null) return null
            item["archive_name"].asText() ?: return null
        }.toSet()
    }
}
