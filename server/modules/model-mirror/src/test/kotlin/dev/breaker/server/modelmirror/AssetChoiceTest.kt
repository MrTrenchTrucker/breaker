package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Steps 2 to 5b: which upstream asset a run takes, against which sha256, and when it downloads nothing. */
class AssetChoiceTest {
    private val parakeet = ModelRegistry.PARAKEET
    private val small = ModelRegistry.SMALL

    /** The upload of 2026-12-24 as GitHub lists it. The asset the registry pins is gone from the release. */
    private val uploadedAgain = UpstreamAsset(
        id = 935169431L,
        name = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        size = 488343609L,
        digest = "sha256:$NEW_SHA256",
        updatedAt = "2026-12-24T15:10:48Z",
        state = "uploaded",
    )

    private val neighbours = listOf(
        uploadedAgain.copy(id = 1L, name = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2"),
        uploadedAgain.copy(id = 2L, name = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2.txt"),
    )

    /** `small` as GitHub lists it: the pinned bytes, and no digest. */
    private val withoutDigest = UpstreamAsset(
        id = 191972150L,
        name = small.archiveName,
        size = 365748162L,
        digest = null,
        updatedAt = "2024-09-11T13:45:12Z",
        state = "uploaded",
    )

    /** The published copy that came from [asset], with [sha256]. */
    private fun published(asset: UpstreamAsset, sha256: String, previous: String? = null) = PublishedCopy(
        archiveName = asset.name,
        sha256 = sha256,
        sizeBytes = asset.size,
        previousSha256 = previous,
        digestSource = DigestSource.GITHUB,
        upstreamRelease = "asr-models",
        upstreamAssetId = asset.id,
        upstreamUpdatedAt = asset.updatedAt,
        fetchedAt = "2026-12-25T03:00:00Z",
    )

    private fun choose(asset: UpstreamAsset, current: PublishedCopy? = null, entry: ModelEntry = parakeet) =
        chooseAsset(entry, neighbours + asset, current)

    private fun refused(reason: MirrorReason, label: String, choice: () -> AssetChoice) =
        assertEquals(label, reason, assertThrows(label, MirrorFailure::class.java) { choice() }.reason)

    @Test
    fun `the archive uploaded again under a new asset id is found by its name`() {
        assertEquals("the registry still pins the asset that is gone", 877710225L, parakeet.assetId)
        assertEquals(AssetChoice.Fetch(uploadedAgain, NEW_SHA256, DigestSource.GITHUB), choose(uploadedAgain))
    }

    @Test
    fun `a release without the archive name is refused`() {
        refused(MirrorReason.UPSTREAM_NAME_MISSING, "only neighbours") { chooseAsset(parakeet, neighbours, null) }
        refused(MirrorReason.UPSTREAM_NAME_MISSING, "an empty release") { chooseAsset(parakeet, emptyList(), null) }
    }

    @Test
    fun `an asset that is still being uploaded does not count`() {
        val starting = uploadedAgain.copy(id = 3L, state = "starter")
        refused(MirrorReason.UPSTREAM_NAME_MISSING, "only the unfinished upload") { choose(starting) }
        assertEquals(
            "the finished one beside it",
            AssetChoice.Fetch(uploadedAgain, NEW_SHA256, DigestSource.GITHUB),
            chooseAsset(parakeet, listOf(starting, uploadedAgain), null),
        )
    }

    @Test
    fun `two assets of one name are refused`() {
        val twice = listOf(uploadedAgain, uploadedAgain.copy(id = 3L))
        refused(MirrorReason.UPSTREAM_NAME_AMBIGUOUS, "two uploads") { chooseAsset(parakeet, twice, null) }
    }

    @Test
    fun `the asset that is already published is left alone before its digest is looked at`() {
        val current = published(uploadedAgain, NEW_SHA256)
        assertEquals(AssetChoice.Unchanged, choose(uploadedAgain.copy(digest = "md5:0"), current))
    }

    @Test
    fun `another id size or date than the published one is looked at again`() {
        val current = published(uploadedAgain, OLD_SHA256)
        val changed = mapOf(
            "id" to uploadedAgain.copy(id = 4L),
            "size" to uploadedAgain.copy(size = uploadedAgain.size + 1),
            "date" to uploadedAgain.copy(updatedAt = "2026-12-25T00:00:00Z"),
        )
        for ((what, asset) in changed) {
            assertEquals("another $what", AssetChoice.Fetch(asset, NEW_SHA256, DigestSource.GITHUB), choose(asset, current))
        }
    }

    @Test
    fun `an asset without a digest is taken with the registry pin when it has the pinned size`() {
        val expected = AssetChoice.Fetch(withoutDigest, small.sha256, DigestSource.REGISTRY_PIN)
        assertEquals(expected, choose(withoutDigest, entry = small))
    }

    @Test
    fun `an asset without a digest and with another size is refused`() {
        for (size in listOf(small.sizeBytes - 1, small.sizeBytes + 1)) {
            refused(MirrorReason.SIZE_MISMATCH, "size $size") { choose(withoutDigest.copy(size = size), entry = small) }
        }
    }

    @Test
    fun `a digest that is not a sha256 is refused`() {
        val unusable = listOf(
            "md5:0123456789abcdef0123456789abcdef", "md5:$NEW_SHA256", "sha512:$NEW_SHA256", NEW_SHA256, "",
            "sha256:", "sha256:${NEW_SHA256.dropLast(1)}", "sha256:${NEW_SHA256}0", "sha256:${NEW_SHA256.dropLast(1)}g",
        )
        for (digest in unusable) {
            refused(MirrorReason.UPSTREAM_DIGEST_UNUSABLE, "digest [$digest]") { choose(uploadedAgain.copy(digest = digest)) }
        }
    }

    @Test
    fun `a digest in capitals is lower-cased`() {
        val capitals = uploadedAgain.copy(digest = "sha256:${NEW_SHA256.uppercase()}")
        assertEquals(AssetChoice.Fetch(capitals, NEW_SHA256, DigestSource.GITHUB), choose(capitals))
    }

    @Test
    fun `a size outside one byte to the stream limit is refused`() {
        val most = parakeet.limits!!.maxStreamBytes
        val largest = uploadedAgain.copy(size = most)
        assertEquals("the limit itself", AssetChoice.Fetch(largest, NEW_SHA256, DigestSource.GITHUB), choose(largest))
        for (size in listOf(most + 1, 0L, -1L)) {
            refused(MirrorReason.UPSTREAM_TOO_LARGE, "size $size") { choose(uploadedAgain.copy(size = size)) }
        }
    }

    @Test
    fun `an entry without limits allows no size`() {
        refused(MirrorReason.UPSTREAM_TOO_LARGE, "no limits") { choose(uploadedAgain, entry = parakeet.copy(limits = null)) }
    }

    @Test
    fun `the published bytes under a new asset id change nothing`() {
        val current = published(uploadedAgain.copy(id = 5L), NEW_SHA256, previous = OLD_SHA256)
        assertEquals(AssetChoice.Unchanged, choose(uploadedAgain, current))
    }

    @Test
    fun `the bytes of the previous copy swap the two copies`() {
        val current = published(uploadedAgain.copy(id = 5L), OLD_SHA256, previous = NEW_SHA256)
        assertEquals(AssetChoice.SwapBack(uploadedAgain, NEW_SHA256, DigestSource.GITHUB), choose(uploadedAgain, current))
    }

    @Test
    fun `new bytes are downloaded when a copy is published`() {
        val current = published(uploadedAgain.copy(id = 5L), OLD_SHA256, previous = "1".repeat(64))
        assertEquals(AssetChoice.Fetch(uploadedAgain, NEW_SHA256, DigestSource.GITHUB), choose(uploadedAgain, current))
    }

    private companion object {
        /** GitHub's digest of asset 935169431. */
        const val NEW_SHA256 = "daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8"

        /** The registry's pin, the bytes of the asset that is gone. */
        const val OLD_SHA256 = "a2bc508667e1016024d4a335627c1f3d866a0b9e70a2279fed299b18e756e3d1"
    }
}
