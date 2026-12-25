package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry

/** What one run does with an entry once the upstream listing is read. */
internal sealed interface AssetChoice {
    /** The published copy is what upstream offers: nothing is downloaded and nothing is written. */
    data object Unchanged : AssetChoice

    /**
     * Upstream went back to the copy before the published one, and the store still holds it: the two
     * swap places in the manifest, nothing is downloaded and nothing is deleted. [sha256] names that
     * copy; [asset] and [digestSource] go into its manifest item.
     */
    data class SwapBack(
        val asset: UpstreamAsset,
        val sha256: String,
        val digestSource: DigestSource,
    ) : AssetChoice

    /** [asset] is not in the store: download it and hold its bytes against [expectedSha256]. */
    data class Fetch(
        val asset: UpstreamAsset,
        val expectedSha256: String,
        val digestSource: DigestSource,
    ) : AssetChoice
}

/** The one digest form GitHub publishes that this module can check. */
private val SHA256_DIGEST = Regex("sha256:([0-9a-fA-F]{64})")

/**
 * Steps 2 to 5b of one run (this module's AGENTS.md, section 3), in that order.
 *
 * The asset is found by the archive's name and never by an asset id: upstream gives a file it uploads
 * again a new id, and the old id then answers 404.
 *
 * @param listing every asset of the entry's upstream release.
 * @param current the published copy of this archive name, or null when there is none yet.
 * @throws MirrorFailure when no asset may be taken.
 */
internal fun chooseAsset(
    entry: ModelEntry,
    listing: List<UpstreamAsset>,
    current: PublishedCopy?,
): AssetChoice {
    val asset = uploadedAsset(entry.archiveName, listing)
    if (current != null && isPublished(asset, current)) return AssetChoice.Unchanged
    val (sha256, source) = expectedDigest(entry, asset)
    // An entry without limits allows no size at all.
    val mostBytes = entry.limits?.maxStreamBytes ?: 0L
    if (asset.size !in 1L..mostBytes) throw MirrorFailure(MirrorReason.UPSTREAM_TOO_LARGE)
    if (sha256 == current?.sha256) return AssetChoice.Unchanged
    if (sha256 == current?.previousSha256) return AssetChoice.SwapBack(asset, sha256, source)
    return AssetChoice.Fetch(asset, sha256, source)
}

private fun uploadedAsset(archiveName: String, listing: List<UpstreamAsset>): UpstreamAsset {
    val found = listing.filter { it.name == archiveName && it.state == "uploaded" }
    if (found.isEmpty()) throw MirrorFailure(MirrorReason.UPSTREAM_NAME_MISSING)
    if (found.size > 1) throw MirrorFailure(MirrorReason.UPSTREAM_NAME_AMBIGUOUS)
    return found.single()
}

private fun isPublished(asset: UpstreamAsset, current: PublishedCopy): Boolean =
    asset.id == current.upstreamAssetId &&
        asset.size == current.sizeBytes &&
        asset.updatedAt == current.upstreamUpdatedAt

/** GitHub's own digest, or the registry pin for an asset GitHub gives no digest for: then only the pinned bytes count. */
private fun expectedDigest(entry: ModelEntry, asset: UpstreamAsset): Pair<String, DigestSource> {
    val published = asset.digest
    if (published == null) {
        if (asset.size != entry.sizeBytes) throw MirrorFailure(MirrorReason.SIZE_MISMATCH)
        return entry.sha256 to DigestSource.REGISTRY_PIN
    }
    val match = SHA256_DIGEST.matchEntire(published) ?: throw MirrorFailure(MirrorReason.UPSTREAM_DIGEST_UNUSABLE)
    return match.groupValues[1].lowercase() to DigestSource.GITHUB
}
