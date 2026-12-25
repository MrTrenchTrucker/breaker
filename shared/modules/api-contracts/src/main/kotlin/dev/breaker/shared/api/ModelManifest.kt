package dev.breaker.shared.api

/**
 * The model copies a server keeps, and the downloads it is running.
 *
 * Mirrors the `ModelManifest` schema in the OpenAPI spec. The members stand in
 * the order the server writes them. An archive in neither list is not on the server.
 */
data class ModelManifest(
    val format: Int,
    val generatedAt: String,
    val models: List<ModelManifestEntry>,
    val fetching: List<ModelManifestFetch>,
) {
    init {
        require(format == 1) {
            "format must be 1"
        }
    }
}

/**
 * One archive the server has checked and hands out.
 *
 * Mirrors the `ModelManifestEntry` schema in the OpenAPI spec. `previousSha256`
 * is null for the first copy, which is why the spec leaves it out of the required list.
 */
data class ModelManifestEntry(
    val archiveName: String,
    val sha256: String,
    val sizeBytes: Long,
    val path: String,
    val previousSha256: String?,
    val digestSource: String,
    val upstreamRelease: String,
    val upstreamAssetId: Long,
    val upstreamUpdatedAt: String,
    val fetchedAt: String,
) {
    init {
        require(sizeBytes >= 1L) {
            "sizeBytes must be at least 1"
        }
    }
}

/**
 * One download the server is running.
 *
 * Mirrors the `ModelManifestFetch` schema in the OpenAPI spec.
 */
data class ModelManifestFetch(
    val archiveName: String,
    val startedAt: String,
)
