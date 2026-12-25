package dev.breaker.server.modelmirror

import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A copy whose archive is gone or cut, while upstream cannot replace it: a phone that finds the name in the manifest
 * asks this server again and again, one that does not find it asks GitHub.
 */
class MirrorLostCopyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val upstream = ScriptedUpstream()
    private val log = ArrayList<String>()
    private lateinit var volume: Volume
    private lateinit var mirror: MirrorRun
    private val name = PARAKEET.archiveName
    private val small = "small".toByteArray()
    private val v1 = "one".toByteArray()
    private val v2 = "two!".toByteArray()

    /** What a run says of the two models while nobody answers and the archive of PARAKEET is lost. */
    private val lostLines = listOf(
        "model-mirror ${SMALL.archiveName} KEPT_OLD UPSTREAM_UNREACHABLE",
        "model-mirror $name NONE_YET UPSTREAM_UNREACHABLE",
    )

    @Before
    fun setUp() = newVolume()

    /** SMALL has one version; PARAKEET has [v2] as its copy and [v1] as the one before. */
    private fun newVolume() {
        volume = Volume(tmp.newFolder().toPath())
        val store = MirrorStore(volume.root, HandClock()) { Long.MAX_VALUE }
        mirror = upstream.run(listOf(SMALL, PARAKEET), store) { log.add(it) }
        upstream.offer(SMALL, 1, small)
        upstream.offer(PARAKEET, 2, v1)
        mirror.run()
        upstream.offer(PARAKEET, 3, v2)
        mirror.run()
        upstream.downloaded.clear()
        upstream.checked.clear()
    }

    private fun run(): List<String> {
        log.clear()
        mirror.run()
        return log.toList()
    }

    private fun copy(): PublishedCopy? =
        ManifestReader.read(Files.readAllBytes(volume.manifestFile))!!.models.firstOrNull { it.archiveName == name }

    /** The text of `models` without the item of PARAKEET, which is the first by its name. */
    private fun withoutParakeet(models: String): String = "[" + models.substringAfter("},")

    @Test
    fun `a lost copy leaves the manifest, nothing else does, and it is back when upstream answers`() {
        for (what in listOf("gone", "cut")) {
            newVolume()
            val expected = withoutParakeet(volume.models())
            assertTrue("the other model is there", SMALL.archiveName in expected)
            if (what == "gone") Files.delete(volume.archive(v2)) else Files.write(volume.archive(v2), byteArrayOf(1))
            val files = volume.archives()
            upstream.listingFailure = MirrorFailure(MirrorReason.UPSTREAM_UNREACHABLE)
            assertEquals(what, lostLines, run())
            assertEquals("$what: what a phone finds", expected, volume.models())
            assertEquals("$what: a phone does not wait", "[]", volume.fetching())
            assertEquals("$what: no file is deleted", files, volume.archives())
            assertTrue("the next run comes after an hour", mirror.someEntryHasNoCopy())

            upstream.listingFailure = null
            assertEquals("model-mirror $name ADDED", run().last())
            assertEquals(what, listOf(3L), upstream.downloaded)
            assertEquals(what, TarFixtures.sha256(v2), copy()?.sha256)
            assertNull("$what: the copy before it lost its name too", copy()?.previousSha256)
            assertArrayEquals(what, v2, Files.readAllBytes(volume.archive(v2)))
        }
    }

    @Test
    fun `a lost copy leaves the manifest at the start, before the first run`() {
        val expected = withoutParakeet(volume.models())
        Files.delete(volume.archive(v2))
        mirror.prepare()
        assertEquals(expected, volume.models())
    }

    @Test
    fun `a copy whose previous archive alone is gone stays in the manifest`() {
        val before = volume.text()
        Files.delete(volume.archive(v1))
        mirror.prepare()
        assertEquals(before, volume.text())
    }

    @Test
    fun `an archive whose size cannot be read is not lost, and a lost one beside it still goes`() {
        val file = volume.archive(v2)
        Files.delete(file)
        // A link to itself: it is there and nobody can read its size.
        Files.createSymbolicLink(file, file.fileName)
        Files.delete(volume.archive(small))
        mirror.prepare()
        assertTrue(name in volume.models())
        assertFalse(SMALL.archiveName in volume.models())
    }

    @Test
    fun `the copy before a lost one is published without a download when upstream goes back to it`() {
        Files.delete(volume.archive(v2))
        mirror.prepare()
        upstream.offer(PARAKEET, 4, v1)
        assertEquals("model-mirror $name ADDED", run().last())
        assertEquals(emptyList<Long>(), upstream.downloaded)
        assertEquals(TarFixtures.sha256(v1), copy()?.sha256)
    }

    @Test
    fun `when the manifest cannot be written the old one stays, the run goes on and the next one tries again`() {
        val before = volume.text()
        Files.delete(volume.archive(v2))
        val block = Files.createDirectory(volume.root.resolve("manifest.json.tmp"))
        upstream.listingFailure = MirrorFailure(MirrorReason.UPSTREAM_UNREACHABLE)
        assertEquals(lostLines, run())
        assertEquals(before, volume.text())
        Files.delete(block)
        run()
        assertFalse(name in volume.models())
    }

    @Test
    fun `a wrong archive the volume holds is read once, not at every run`() {
        Files.delete(volume.manifestFile)
        Files.write(volume.archive(v2), "!owt".toByteArray())
        upstream.checkFailure = MirrorFailure(MirrorReason.DIGEST_MISMATCH)
        repeat(2) { assertEquals("model-mirror $name NONE_YET DIGEST_MISMATCH", run().last()) }
        assertEquals("one read in two runs", 1, upstream.checked.count { it == volume.archive(v2) })
        assertEquals("and one download", listOf(3L), upstream.downloaded.filter { it == 3L })
    }
}
