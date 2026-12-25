package dev.breaker.server.modelmirror

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The files of the volume: what is there after each step, and after a step that failed. */
class MirrorStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = HandClock()
    private lateinit var volume: Volume
    private lateinit var store: MirrorStore
    private val name = PARAKEET.archiveName
    private val v1 = "one".toByteArray()
    private val v2 = "two!".toByteArray()

    @Before
    fun setUp() {
        volume = Volume(tmp.root.toPath().resolve("models"))
        store = MirrorStore(volume.root, clock) { 1L }
        store.prepare()
    }

    private fun copyOf(bytes: ByteArray, archiveName: String = name) = PublishedCopy(
        archiveName = archiveName,
        sha256 = TarFixtures.sha256(bytes),
        sizeBytes = bytes.size.toLong(),
        previousSha256 = null,
        digestSource = DigestSource.GITHUB,
        upstreamRelease = "asr-models",
        upstreamAssetId = bytes.size.toLong(),
        upstreamUpdatedAt = "2026-12-24T15:10:48Z",
        fetchedAt = "",
    )

    private fun publish(bytes: ByteArray, archiveName: String = name) {
        store.beginFetch(archiveName)
        val part = store.stagingFile(archiveName)
        Files.write(part, bytes)
        store.publish(part, copyOf(bytes, archiveName))
    }

    private fun assertStoreFails(action: () -> Unit) {
        val failure = assertThrows(MirrorFailure::class.java) { action() }
        assertEquals(MirrorReason.STORE_FAILED, failure.reason)
        assertNull("the text of the cause can hold a path", failure.cause)
    }

    /** From now on a manifest cannot be written: a folder stands where its next version goes. */
    private fun breakManifestWrites(): Path = Files.createDirectory(volume.root.resolve("manifest.json.tmp"))

    @Test
    fun `a new volume holds no manifest until the first download begins`() {
        assertFalse(Files.exists(volume.manifestFile))
        assertNull(store.manifest())
        store.beginFetch(name)
        assertEquals("[]", volume.models())
        assertEquals("""[{"archive_name":"$name","started_at":"2026-12-25T03:00:00Z"}]""", volume.fetching())
    }

    @Test
    fun `a published copy lies under its sha256 and its name leaves fetching in the same write`() {
        clock.now = Instant.parse("2026-12-25T04:05:06.999Z")
        publish(v1)
        assertEquals(setOf(archiveName(v1)), volume.archives())
        assertEquals(emptySet<String>(), volume.parts())
        assertEquals("[]", volume.fetching())
        assertEquals(copyOf(v1).copy(fetchedAt = "2026-12-25T04:05:06Z"), store.current(name))
        assertEquals("2026-12-25T04:05:06Z", store.manifest()?.generatedAt)
        assertTrue("the first copy has no previous one", "\"previous_sha256\":null" in volume.models())
    }

    @Test
    fun `another user, as sync-api is one, may read the files and not write them`() {
        publish(v1)
        val archive = volume.root.resolve("archives").resolve(archiveName(v1))
        for (file in listOf(volume.manifestFile, archive)) {
            val mode = PosixFilePermissions.toString(Files.getPosixFilePermissions(file))
            assertTrue("the mode of ${file.fileName} is $mode", mode.endsWith("r--"))
        }
    }

    @Test
    fun `the archives of another name stay`() {
        publish(v1, SMALL.archiveName)
        publish(v2)
        publish("three".toByteArray())
        publish("fourth".toByteArray())
        assertEquals(TarFixtures.sha256(v1), store.current(SMALL.archiveName)?.sha256)
        assertEquals(3, volume.archives().size)
        assertTrue(archiveName(v1) in volume.archives())
    }

    @Test
    fun `a manifest that cannot be written publishes nothing and leaves no archive behind`() {
        publish(v1)
        val before = volume.models()
        store.beginFetch(name)
        val part = Files.write(store.stagingFile(name), v2)
        val block = breakManifestWrites()
        assertStoreFails { store.publish(part, copyOf(v2)) }
        assertEquals(before, volume.models())
        assertEquals(setOf(archiveName(v1)), volume.archives())

        // The name could not leave the file either; it does with the next write.
        assertStoreFails { store.abandonFetch(name) }
        assertTrue(name in volume.fetching())
        Files.delete(block)
        store.beginFetch(SMALL.archiveName)
        assertFalse(name in volume.fetching())
    }

    @Test
    fun `a swap takes the size from the file and a missing file is refused`() {
        publish(v1)
        publish(v2)
        val asset = UpstreamAsset(77, name, 999, null, "2026-12-26T00:00:00Z", "uploaded")
        val published = store.current(name)!!
        clock.now = Instant.parse("2026-12-26T01:00:00Z")
        store.swapBack(name, TarFixtures.sha256(v1), asset, DigestSource.REGISTRY_PIN)
        val back = published.copy(
            sha256 = TarFixtures.sha256(v1),
            sizeBytes = v1.size.toLong(),
            previousSha256 = TarFixtures.sha256(v2),
            digestSource = DigestSource.REGISTRY_PIN,
            upstreamAssetId = 77,
            upstreamUpdatedAt = "2026-12-26T00:00:00Z",
            fetchedAt = "2026-12-26T01:00:00Z",
        )
        assertEquals(back, store.current(name))
        assertEquals(setOf(archiveName(v1), archiveName(v2)), volume.archives())

        Files.delete(volume.root.resolve("archives").resolve(archiveName(v2)))
        val before = volume.text()
        assertStoreFails { store.swapBack(name, TarFixtures.sha256(v2), asset, DigestSource.GITHUB) }
        assertEquals(before, volume.text())
    }

    @Test
    fun `a start clears the parts and the running names a crash left and keeps the copies`() {
        publish(v1)
        store.beginFetch(name)
        Files.write(store.stagingFile(name), v2)
        val models = volume.models()
        MirrorStore(volume.root, clock).prepare()
        assertEquals("[]", volume.fetching())
        assertEquals(models, volume.models())
        assertEquals(emptySet<String>(), volume.parts())
        assertEquals(setOf(archiveName(v1)), volume.archives())
    }

    @Test
    fun `a start with nothing to clear does not write the manifest`() {
        publish(v1)
        val before = volume.text()
        clock.now = Instant.parse("2026-12-27T00:00:00Z")
        MirrorStore(volume.root, clock).prepare()
        assertEquals(before, volume.text())
    }

    @Test
    fun `a manifest nobody can read counts as no copies`() {
        publish(v1)
        Files.writeString(volume.manifestFile, "{")
        assertNull(store.current(name))
        publish(v2)
        assertEquals(TarFixtures.sha256(v2), store.current(name)?.sha256)
        assertEquals("nothing is deleted", setOf(archiveName(v1), archiveName(v2)), volume.archives())
    }
}
