package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** One run: the outcome of each entry, what it leaves on the volume and the line it logs. */
class MirrorRunTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val upstream = ScriptedUpstream()
    private val log = ArrayList<String>()
    private var usable = Long.MAX_VALUE
    private lateinit var volume: Volume
    private lateinit var store: MirrorStore
    private val name = PARAKEET.archiveName
    private val v1 = "one".toByteArray()
    private val v2 = "two!".toByteArray()
    private val v3 = "three".toByteArray()

    @Before
    fun setUp() {
        volume = Volume(tmp.root.toPath())
        store = MirrorStore(volume.root, HandClock()) { usable }
    }

    /** One run over [entries]; gives its log lines. After every run the files the manifest names are there. */
    private fun run(vararg entries: ModelEntry = arrayOf(PARAKEET)): List<String> {
        log.clear()
        upstream.run(entries.toList(), store) { log.add(it) }.run()
        for (copy in store.manifest()?.models.orEmpty()) {
            for (sha256 in listOfNotNull(copy.sha256, copy.previousSha256)) {
                assertTrue("the manifest names $sha256 and no such file is there", "$sha256.tar.bz2" in volume.archives())
            }
        }
        return log.toList()
    }

    private fun offerAndRun(id: Long, bytes: ByteArray): List<String> {
        upstream.offer(PARAKEET, id, bytes)
        return run()
    }

    @Test
    fun `the first copy is ADDED with no previous one`() {
        assertEquals(listOf("model-mirror $name ADDED"), offerAndRun(1, v1))
        val copy = store.current(name)!!
        assertEquals(TarFixtures.sha256(v1), copy.sha256)
        assertEquals(null, copy.previousSha256)
        assertEquals(DigestSource.GITHUB, copy.digestSource)
        assertEquals(PARAKEET.release, copy.upstreamRelease)
        assertEquals(1L, copy.upstreamAssetId)
        assertEquals(setOf(archiveName(v1)), volume.archives())
    }

    @Test
    fun `the same upload again is UNCHANGED and nothing is downloaded or written`() {
        offerAndRun(1, v1)
        val before = volume.text()
        assertEquals(listOf("model-mirror $name UNCHANGED"), run())
        assertEquals("the same bytes under a new id", listOf("model-mirror $name UNCHANGED"), offerAndRun(2, v1))
        assertEquals(listOf(1L), upstream.downloaded)
        assertEquals(before, volume.text())
    }

    @Test
    fun `a third version deletes the first file and no other`() {
        offerAndRun(1, v1)
        assertEquals(listOf("model-mirror $name UPDATED"), offerAndRun(2, v2))
        assertEquals(setOf(archiveName(v1), archiveName(v2)), volume.archives())
        assertEquals(TarFixtures.sha256(v1), store.current(name)?.previousSha256)
        assertEquals(listOf("model-mirror $name UPDATED"), offerAndRun(3, v3))
        assertEquals(setOf(archiveName(v2), archiveName(v3)), volume.archives())
        assertEquals(TarFixtures.sha256(v2), store.current(name)?.previousSha256)
    }

    @Test
    fun `an upload that goes back to the previous copy swaps the two and downloads and deletes nothing`() {
        offerAndRun(1, v1)
        offerAndRun(2, v2)
        assertEquals(listOf("model-mirror $name UPDATED"), offerAndRun(3, v1))
        assertEquals(listOf(1L, 2L), upstream.downloaded)
        assertEquals(setOf(archiveName(v1), archiveName(v2)), volume.archives())
        val copy = store.current(name)!!
        assertEquals(TarFixtures.sha256(v1), copy.sha256)
        assertEquals(TarFixtures.sha256(v2), copy.previousSha256)
        assertEquals("the item names the new upload, so the next run is UNCHANGED", 3L, copy.upstreamAssetId)
        assertEquals(listOf("model-mirror $name UNCHANGED"), run())
    }

    @Test
    fun `a failed check keeps the old copy, its previous one and the text of models`() {
        offerAndRun(1, v1)
        offerAndRun(2, v2)
        val before = volume.models()
        val reasons = listOf(MirrorReason.SIZE_MISMATCH, MirrorReason.DIGEST_MISMATCH, MirrorReason.UNPACK_REFUSED)
        for ((index, reason) in reasons.withIndex()) {
            upstream.checkFailure = MirrorFailure(reason)
            assertEquals(listOf("model-mirror $name KEPT_OLD $reason"), offerAndRun(3L + index, v3))
            assertEquals("the models after $reason", before, volume.models())
            assertEquals(setOf(archiveName(v1), archiveName(v2)), volume.archives())
            assertEquals("the running downloads after $reason", "[]", volume.fetching())
            assertEquals(emptySet<String>(), volume.parts())
        }
    }

    @Test
    fun `a failed check with no copy is NONE_YET and the manifest names nothing`() {
        upstream.checkFailure = MirrorFailure(MirrorReason.UNPACK_REFUSED)
        assertEquals(listOf("model-mirror $name NONE_YET UNPACK_REFUSED"), offerAndRun(1, v1))
        assertEquals("[]", volume.models())
        assertEquals("[]", volume.fetching())
        assertEquals(emptySet<String>(), volume.archives())
        assertEquals(emptySet<String>(), volume.parts())
    }

    @Test
    fun `a failed download leaves no part and no running name`() {
        upstream.downloadFailure = MirrorFailure(MirrorReason.UPSTREAM_RATE_LIMITED)
        assertEquals(listOf("model-mirror $name NONE_YET UPSTREAM_RATE_LIMITED"), offerAndRun(1, v1))
        assertEquals("[]", volume.fetching())
        assertEquals(emptySet<String>(), volume.parts())
    }

    @Test
    fun `an upload that leaves less than 64 MiB free is NO_SPACE and nothing begins`() {
        usable = v1.size + 64L * 1024 * 1024 - 1
        assertEquals(listOf("model-mirror $name NONE_YET NO_SPACE"), offerAndRun(1, v1))
        assertEquals(emptyList<Long>(), upstream.downloaded)
        assertFalse("no download, no manifest", Files.exists(volume.manifestFile))
        usable++
        assertEquals("exactly enough", listOf("model-mirror $name ADDED"), run())
    }

    @Test
    fun `the manifest lists the name while its download runs and the old copy stays in it`() {
        offerAndRun(1, v1)
        val before = volume.models()
        val seen = ArrayList<String>()
        upstream.whileDownloading = {
            seen.add(volume.fetching())
            seen.add(volume.models())
        }
        offerAndRun(2, v2)
        assertEquals(listOf("""[{"archive_name":"$name","started_at":"2026-12-25T03:00:00Z"}]""", before), seen)
        assertEquals("[]", volume.fetching())
    }

    @Test
    fun `an error of a step ends that entry with the reason of the step and the next one still runs`() {
        upstream.offer(SMALL, 1, v1)
        upstream.offer(KEYWORD, 2, v2)
        upstream.downloadFailure = StackOverflowError("/secret")
        assertEquals(
            listOf(SMALL, KEYWORD).map { "model-mirror ${it.archiveName} NONE_YET DOWNLOAD_FAILED" },
            run(SMALL, KEYWORD),
        )
        upstream.downloadFailure = null
        upstream.checkFailure = IOException("/secret")
        assertEquals("model-mirror ${SMALL.archiveName} NONE_YET UNPACK_REFUSED", run(SMALL, KEYWORD).first())
        upstream.checkFailure = null
        upstream.listingFailure = IllegalStateException("/secret")
        assertEquals("model-mirror ${SMALL.archiveName} NONE_YET UPSTREAM_BAD_ANSWER", run(SMALL, KEYWORD).first())
        assertEquals("[]", volume.fetching())
    }

    @Test
    fun `a volume that cannot be written is STORE_FAILED for each entry that needs it`() {
        offerAndRun(1, v1)
        upstream.offer(SMALL, 2, v2)
        Files.createDirectory(volume.root.resolve("manifest.json.tmp"))
        assertEquals(
            listOf("model-mirror ${SMALL.archiveName} NONE_YET STORE_FAILED", "model-mirror $name UNCHANGED"),
            run(SMALL, PARAKEET),
        )
        assertEquals(listOf("model-mirror $name KEPT_OLD STORE_FAILED"), offerAndRun(3, v3))
        assertEquals("nothing is downloaded that cannot be announced", listOf(1L), upstream.downloaded)
    }

    @Test
    fun `entries of one release share one listing, a failed one too`() {
        run(SMALL, PARAKEET, KEYWORD)
        assertEquals(listOf(SMALL.release, KEYWORD.release), upstream.listed)
        upstream.listed.clear()
        upstream.listingFailure = MirrorFailure(MirrorReason.UPSTREAM_UNREACHABLE)
        val lines = run(SMALL, PARAKEET)
        assertEquals(listOf(SMALL.release), upstream.listed)
        assertEquals(
            listOf(SMALL, PARAKEET).map { "model-mirror ${it.archiveName} NONE_YET UPSTREAM_UNREACHABLE" },
            lines,
        )
        upstream.listingFailure = null
        run(SMALL)
        assertEquals("the next run asks again", 2, upstream.listed.size)
    }

    @Test
    fun `an entry with no release asks nobody`() {
        assertEquals(listOf("model-mirror $name NONE_YET UPSTREAM_NAME_MISSING"), run(PARAKEET.copy(release = "")))
        assertEquals(emptyList<String>(), upstream.listed)
    }

    @Test
    fun `an entry has no copy until its first one is published`() {
        val run = upstream.run(listOf(SMALL, PARAKEET), store) { log.add(it) }
        upstream.offer(SMALL, 1, v1)
        run.run()
        assertTrue("parakeet has none", run.someEntryHasNoCopy())
        upstream.offer(PARAKEET, 2, v2)
        run.run()
        assertFalse(run.someEntryHasNoCopy())
    }

    @Test
    fun `the mirror set is the hosted entries, the speech models first`() {
        assertEquals(listOf(SMALL, PARAKEET, KEYWORD).map { it.id }, MirrorRun.mirrorSet().map { it.id })
    }
}
