package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a run does with a volume somebody or something damaged: it mends a copy and never deletes on a guess. */
class MirrorMendTest {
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
    private val other = "small".toByteArray()

    /** The ways an archive is not what the manifest says. */
    private val damages = listOf("gone", "cut", "longer")

    @Before
    fun setUp() = newVolume()

    private fun newVolume() {
        volume = Volume(tmp.newFolder().toPath())
        store = MirrorStore(volume.root, HandClock()) { usable }
    }

    private fun run(vararg entries: ModelEntry = arrayOf(PARAKEET)): List<String> {
        log.clear()
        upstream.run(entries.toList(), store) { log.add(it) }.run()
        return log.toList()
    }

    private fun offerAndRun(id: Long, bytes: ByteArray): List<String> {
        upstream.offer(PARAKEET, id, bytes)
        return run()
    }

    /** A run in which [lose] happens after it looked over the volume and before it is the turn of PARAKEET. */
    private fun runAndLose(lose: () -> Unit): List<String> {
        upstream.offer(SMALL, 90, other)
        upstream.whileDownloading = {
            upstream.whileDownloading = {}
            lose()
        }
        return run(SMALL, PARAKEET)
    }

    private fun damage(file: Path, how: String) {
        when (how) {
            "gone" -> Files.delete(file)
            "cut" -> Files.write(file, Files.readAllBytes(file).copyOf(2))
            else -> Files.write(file, Files.readAllBytes(file) + byteArrayOf(7))
        }
    }

    private fun assertCopies(what: String, current: ByteArray, previous: ByteArray?) {
        val copy = store.current(name)
        assertEquals("$what: the current copy", TarFixtures.sha256(current), copy?.sha256)
        assertEquals("$what: the previous copy", previous?.let(TarFixtures::sha256), copy?.previousSha256)
        val files = listOfNotNull(current, previous).map(::archiveName).toSet()
        assertEquals("$what: the files", files, volume.archives() - archiveName(other))
        for (bytes in listOfNotNull(current, previous)) {
            assertArrayEquals("$what: the bytes", bytes, Files.readAllBytes(volume.archive(bytes)))
        }
    }

    @Test
    fun `a copy whose archive is gone or has another size is downloaded again`() {
        for (what in damages) {
            newVolume()
            offerAndRun(1, v1)
            damage(volume.archive(v1), what)
            assertEquals(what, listOf("model-mirror $name ADDED"), run())
            assertCopies(what, v1, null)
            assertEquals("$what: mended once", listOf("model-mirror $name UNCHANGED"), run())
        }
        assertEquals("two downloads for each", 2 * damages.size, upstream.downloaded.size)
    }

    @Test
    fun `a copy that is lost in the middle of a run keeps its previous one`() {
        offerAndRun(1, v1)
        offerAndRun(2, v2)
        assertEquals("model-mirror $name ADDED", runAndLose { Files.delete(volume.archive(v2)) }.last())
        assertCopies("mended", v2, v1)
        assertEquals("the swap still works", listOf("model-mirror $name UPDATED"), offerAndRun(3, v1))
        assertEquals(listOf(1L, 2L, 90L, 2L), upstream.downloaded)
    }

    @Test
    fun `a copy that is lost while the next version is downloaded does not become the previous one`() {
        for (what in damages) {
            newVolume()
            offerAndRun(1, v1)
            offerAndRun(2, v2)
            upstream.whileDownloading = { damage(volume.archive(v2), what) }
            offerAndRun(3, v3)
            upstream.whileDownloading = {}
            assertCopies(what, v3, v1)
        }
    }

    @Test
    fun `going back to a previous copy that is gone or has another size is a download`() {
        for (what in damages) {
            newVolume()
            offerAndRun(1, v1)
            offerAndRun(2, v2)
            damage(volume.archive(v1), what)
            upstream.downloaded.clear()
            assertEquals(what, listOf("model-mirror $name UPDATED"), offerAndRun(3, v1))
            assertEquals(what, listOf(3L), upstream.downloaded)
            assertCopies(what, v1, v2)
        }
    }

    @Test
    fun `a previous copy that is gone is not named again`() {
        offerAndRun(1, v1)
        offerAndRun(2, v2)
        runAndLose {
            Files.delete(volume.archive(v1))
            Files.delete(volume.archive(v2))
        }
        assertCopies("both gone", v2, null)
    }

    @Test
    fun `an archive that cannot be looked at is not taken for a missing one`() {
        offerAndRun(1, v1)
        val file = volume.archive(v1)
        Files.delete(file)
        // A link to itself: it is there and nobody can read its size.
        Files.createSymbolicLink(file, file.fileName)
        assertEquals(listOf("model-mirror $name NONE_YET STORE_FAILED"), run())
        assertEquals(listOf(1L), upstream.downloaded)
        assertTrue(Files.isSymbolicLink(file))
    }

    @Test
    fun `a manifest nobody can read costs no archive and the run says so once`() {
        val unreadable = listOf("{", "", """{"format":2,"generated_at":"x","models":[],"fetching":[]}""")
        for (text in unreadable) {
            newVolume()
            upstream.downloaded.clear()
            upstream.offer(SMALL, 1, v1)
            upstream.offer(PARAKEET, 2, v2)
            run(SMALL, PARAKEET)
            upstream.withdraw(SMALL)
            Files.writeString(volume.manifestFile, text)
            val lines = listOf("NONE_YET UPSTREAM_NAME_MISSING", "ADDED")
            val expected = listOf("model-mirror ${SMALL.archiveName} ${lines[0]}", "model-mirror $name ${lines[1]}")
            assertEquals("[$text]", listOf(UNREADABLE) + expected, run(SMALL, PARAKEET))
            assertEquals("[$text]", setOf(archiveName(v1), archiveName(v2)), volume.archives())
            assertNull("nobody knows what the archive of small is", store.current(SMALL.archiveName))
            assertEquals("the archive of parakeet is found again", listOf(1L, 2L), upstream.downloaded)

            upstream.offer(PARAKEET, 3, v3)
            assertEquals("the new manifest is readable", 2, run(SMALL, PARAKEET).size)
            assertTrue("a later run leaves it too", archiveName(v1) in volume.archives())
        }
    }

    @Test
    fun `a failed publish leaves an archive that was there before it`() {
        offerAndRun(1, v1)
        Files.writeString(volume.manifestFile, "{")
        Files.createDirectory(volume.root.resolve("manifest.json.tmp"))
        assertEquals(listOf(UNREADABLE, "model-mirror $name NONE_YET STORE_FAILED"), run())
        assertEquals(setOf(archiveName(v1)), volume.archives())
    }

    @Test
    fun `an unreadable manifest is set aside at the start, so a phone finds an empty one and takes another source`() {
        offerAndRun(1, v1)
        upstream.listingFailure = MirrorFailure(MirrorReason.UPSTREAM_UNREACHABLE)
        val mirror = upstream.run(listOf(PARAKEET), store) { log.add(it) }
        for (text in listOf("{", "")) {
            log.clear()
            Files.writeString(volume.manifestFile, text)
            mirror.prepare()
            assertEquals("what a phone finds after [$text]", "[]", volume.models())
            assertEquals("[]", volume.fetching())
            assertEquals("the newest text is kept", text, Files.readString(volume.unreadableFile))
            assertEquals(listOf(UNREADABLE), log)
        }
        mirror.run()
        assertEquals("told once", listOf(UNREADABLE, "model-mirror $name NONE_YET UPSTREAM_UNREACHABLE"), log)
        assertEquals("", Files.readString(volume.unreadableFile))
        assertEquals(setOf(archiveName(v1)), volume.archives())
    }

    @Test
    fun `an unreadable manifest is gone also when no other can be written, and the next start writes the empty one`() {
        offerAndRun(1, v1)
        Files.writeString(volume.manifestFile, "{")
        val block = Files.createDirectory(volume.root.resolve("manifest.json.tmp"))
        val mirror = upstream.run(listOf(PARAKEET), store) { log.add(it) }
        assertThrows(MirrorFailure::class.java) { mirror.prepare() }
        assertFalse("a phone gets no manifest at all", Files.exists(volume.manifestFile))
        Files.delete(block)
        mirror.prepare()
        assertEquals("[]", volume.models())
    }

    @Test
    fun `an archive the volume still holds is published without a download, also with no space left`() {
        for (deleted in listOf(true, false)) {
            usable = Long.MAX_VALUE
            newVolume()
            offerAndRun(1, v1)
            upstream.downloaded.clear()
            if (deleted) Files.delete(volume.manifestFile) else Files.writeString(volume.manifestFile, "{")
            usable = 0
            assertEquals("model-mirror $name ADDED", run().last())
            assertEquals(emptyList<Long>(), upstream.downloaded)
            assertCopies("published again", v1, null)
            assertEquals("[]", volume.fetching())
        }
    }

    @Test
    fun `an archive the volume still holds is not published when it fails the check`() {
        offerAndRun(1, v1)
        Files.delete(volume.manifestFile)
        Files.write(volume.archive(v1), "eno".toByteArray())
        assertEquals(listOf("model-mirror $name ADDED"), run())
        assertEquals("the right bytes are downloaded", listOf(1L, 1L), upstream.downloaded)
        assertCopies("downloaded", v1, null)
    }

    @Test
    fun `when the current copy is gone and upstream went back, the previous one is published without a download`() {
        offerAndRun(1, v1)
        offerAndRun(2, v2)
        Files.delete(volume.archive(v2))
        assertEquals(listOf("model-mirror $name ADDED"), offerAndRun(3, v1))
        assertEquals(listOf(1L, 2L), upstream.downloaded)
        assertCopies("the previous one", v1, null)
    }

    private companion object {
        const val UNREADABLE =
            "model-mirror manifest.json UNREADABLE: kept as manifest.json.unreadable, no archive is deleted"
    }
}
