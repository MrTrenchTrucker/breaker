package dev.breaker.server.modelmirror

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a publish leaves on the volume when one of its steps fails, and what the item of a published copy says. */
class MirrorPublishTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val upstream = ScriptedUpstream()
    private val log = ArrayList<String>()
    private lateinit var volume: Volume
    private lateinit var store: MirrorStore
    private val name = PARAKEET.archiveName
    private val v1 = "one".toByteArray()
    private val v2 = "two!".toByteArray()
    private val v3 = "three".toByteArray()

    /** Where the store writes the next manifest: a folder in this place stands for a disk that is full. */
    private lateinit var nextManifest: Path

    @Before
    fun setUp() {
        volume = Volume(tmp.root.toPath())
        nextManifest = volume.root.resolve("manifest.json.tmp")
        store = MirrorStore(volume.root, HandClock()) { Long.MAX_VALUE }
        // As the start of the process does, so the folders are there.
        store.prepare()
    }

    /** One run over PARAKEET; gives its log line without the name. */
    private fun run(): String {
        log.clear()
        upstream.run(listOf(PARAKEET), store) { log.add(it) }.run()
        return log.single().removePrefix("model-mirror $name ")
    }

    private fun offerAndRun(id: Long, bytes: ByteArray): String {
        upstream.offer(PARAKEET, id, bytes)
        return run()
    }

    /** [v2] is the current copy and [v1] the previous one. */
    private fun publishTwo() {
        offerAndRun(1, v1)
        assertEquals("UPDATED", offerAndRun(2, v2))
    }

    @Test
    fun `a manifest that cannot be written costs neither the current nor the previous copy`() {
        publishTwo()
        val before = volume.models()
        upstream.whileDownloading = { Files.createDirectory(nextManifest) }
        val line = offerAndRun(3, v3)
        assertEquals(setOf(archiveName(v1), archiveName(v2)), volume.archives())
        assertEquals(before, volume.models())
        assertEquals("KEPT_OLD STORE_FAILED", line)
    }

    @Test
    fun `an archive that cannot be moved into place is not named`() {
        publishTwo()
        val before = volume.models()
        // A file does not take the place of a folder that holds something.
        upstream.whileDownloading = { Files.createDirectories(volume.archive(v3).resolve("in the way")) }
        val line = offerAndRun(3, v3)
        assertEquals("what the manifest names", before, volume.models())
        assertEquals("KEPT_OLD STORE_FAILED", line)
        assertTrue(volume.archives().containsAll(setOf(archiveName(v1), archiveName(v2))))
    }

    @Test
    fun `a name that a full disk left in fetching goes at the next run, also when upstream does not answer`() {
        upstream.whileDownloading = { Files.createDirectory(nextManifest) }
        upstream.downloadFailure = MirrorFailure(MirrorReason.DOWNLOAD_FAILED)
        assertEquals("NONE_YET DOWNLOAD_FAILED", offerAndRun(1, v1))
        assertTrue("the name could not leave the manifest", name in volume.fetching())
        Files.delete(nextManifest)
        upstream.listingFailure = MirrorFailure(MirrorReason.UPSTREAM_UNREACHABLE)
        assertEquals("NONE_YET UPSTREAM_UNREACHABLE", run())
        assertEquals("[]", volume.fetching())
    }

    @Test
    fun `an old archive that cannot be deleted does not fail the update`() {
        publishTwo()
        // The third version replaces the first one, and a folder that holds something cannot be deleted.
        Files.delete(volume.archive(v1))
        Files.createDirectories(volume.archive(v1).resolve("in the way"))
        assertEquals("UPDATED", offerAndRun(3, v3))
        assertEquals(TarFixtures.sha256(v3), store.current(name)?.sha256)
        assertTrue("the delete was tried and failed", Files.isDirectory(volume.archive(v1)))
    }

    @Test
    fun `the item says what the upload is and not what the registry pins`() {
        upstream.offer(PARAKEET, 2, v2, updatedAt = "2026-12-26T00:00:00Z")
        run()
        val expected = PublishedCopy(
            archiveName = name,
            sha256 = TarFixtures.sha256(v2),
            sizeBytes = 4,
            previousSha256 = null,
            digestSource = DigestSource.GITHUB,
            upstreamRelease = PARAKEET.release,
            upstreamAssetId = 2,
            upstreamUpdatedAt = "2026-12-26T00:00:00Z",
            fetchedAt = "2026-12-25T03:00:00Z",
        )
        assertEquals(listOf(expected), store.manifest()?.models)
    }

    @Test
    fun `the item of an upload without a digest says that the registry pin was the measure`() {
        val pinned = PARAKEET.copy(sha256 = TarFixtures.sha256(v1), sizeBytes = 3)
        val asset = UpstreamAsset(9, name, 3, null, "2026-12-26T00:00:00Z", "uploaded")
        MirrorRun(
            entries = listOf(pinned),
            store = store,
            list = { listOf(asset) },
            download = { _, target -> Files.write(target, v1) },
            check = upstream::check,
            log = { log.add(it) },
        ).run()
        assertEquals(listOf("model-mirror $name ADDED"), log)
        assertEquals(listOf(DigestSource.REGISTRY_PIN), store.manifest()?.models?.map { it.digestSource })
    }
}
