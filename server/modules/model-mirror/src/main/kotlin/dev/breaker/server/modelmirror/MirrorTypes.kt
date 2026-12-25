package dev.breaker.server.modelmirror

/** One asset of an upstream GitHub release, as the listing gives it. [digest] is null when GitHub publishes none. */
internal data class UpstreamAsset(
    val id: Long,
    val name: String,
    val size: Long,
    val digest: String?,
    val updatedAt: String,
    val state: String,
)

/** Why a run left an archive as it was: the closed list of the card, section 6, in its order. */
internal enum class MirrorReason {
    UPSTREAM_UNREACHABLE,
    UPSTREAM_RATE_LIMITED,
    UPSTREAM_BAD_ANSWER,
    UPSTREAM_NAME_MISSING,
    UPSTREAM_NAME_AMBIGUOUS,
    UPSTREAM_DIGEST_UNUSABLE,
    UPSTREAM_TOO_LARGE,
    NO_SPACE,
    DOWNLOAD_FAILED,
    SIZE_MISMATCH,
    DIGEST_MISMATCH,
    UNPACK_REFUSED,
    STORE_FAILED,
}

/** What one run did with one archive name: the closed list of the card, section 6, in its order. */
internal enum class MirrorOutcome {
    UNCHANGED,
    ADDED,
    UPDATED,
    KEPT_OLD,
    NONE_YET,
}

/**
 * The only way a step of a run says no. It carries the reason and nothing else: an address, a path or the
 * message of another exception never reaches the log through it.
 */
internal class MirrorFailure(val reason: MirrorReason) : Exception(reason.name)

/** Where the sha256 an archive was checked against came from; [text] is the word in the manifest. */
internal enum class DigestSource(val text: String) {
    GITHUB("github"),
    REGISTRY_PIN("registry_pin"),
}

/** One published archive: one item of `models` in the manifest. Its `path` is made from [sha256] when it is written. */
internal data class PublishedCopy(
    val archiveName: String,
    val sha256: String,
    val sizeBytes: Long,
    val previousSha256: String?,
    val digestSource: DigestSource,
    val upstreamRelease: String,
    val upstreamAssetId: Long,
    val upstreamUpdatedAt: String,
    val fetchedAt: String,
)

/** One download that runs now: one item of `fetching` in the manifest. */
internal data class FetchingItem(
    val archiveName: String,
    val startedAt: String,
)

/** The content of `manifest.json`. */
internal data class Manifest(
    val generatedAt: String,
    val models: List<PublishedCopy>,
    val fetching: List<FetchingItem>,
)
