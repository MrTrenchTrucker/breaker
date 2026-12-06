package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelFamily
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Resume through the real installer: the sweep keeps the partial of the model being installed and
 * clears every other one, the free-space check counts only the bytes still to come, and the digest
 * check still judges the whole file, deleting the partial and its sidecar when it refuses.
 */
class ModelInstallerResumeTest {

    private companion object {
        /** Plenty of room, but not Long.MAX_VALUE: the space check adds freed bytes to it. */
        const val ROOM = 1L shl 40
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val sink = RecordingSink()

    private class RecordingSink : ModelDebugSink {
        val lines = ArrayList<String>()
        override fun debug(message: String) { lines.add(message) }
    }

    private fun refused(result: ModelInstaller.InstallResult, claim: String): ModelInstaller.InstallResult.Refused =
        result as? ModelInstaller.InstallResult.Refused ?: throw AssertionError("$claim: expected a refusal but got $result")

    // (b), through the installer
    @Test
    fun `a download broken off on one install is resumed by the next and installs`() {
        val store = LocalModelStore(tmp.newFolder("models"))
        val archive = TarFixtures.tinyArchive()
        val entry = testEntry(sha256 = httpTestSha256Hex(archive), sizeBytes = archive.size.toLong())
        val breakAt = archive.size / 2
        val first = ModelInstaller(store, fetcherOf(FakeOpener(serve(breakingOk(archive, breakAt)))), sink, usableSpace = { ROOM })
        assertEquals(ModelInstaller.Refusal.FETCH_FAILED, refused(first.install(entry), "first install").refusal)
        val staging = store.stagingDirectory()
        assertEquals("the partial waits for the next try", listOf("tiny.download", "tiny.download.meta"), stagedNames(staging))

        val opener = FakeOpener(serve(partialReply(archive, breakAt)))
        val result = ModelInstaller(store, fetcherOf(opener), sink, usableSpace = { ROOM }).install(entry)
        assertEquals(ModelInstaller.InstallResult.Installed("tiny", entry.sha256), result)
        assertEquals("the second install asked for the rest", "bytes=$breakAt-", opener.requests[0].header("Range"))
        assertArrayEquals("the installed archive is the whole file", archive, store.archiveFile("tiny").readBytes())
        assertEquals("nothing of the download is left in staging", emptyList<String>(), stagedNames(staging).filter { it.startsWith("tiny.download") })
    }

    // (e)
    @Test
    fun `a resumed file whose bytes are wrong is refused by the digest and the partial and sidecar are deleted`() {
        val store = LocalModelStore(tmp.newFolder("models"))
        val archive = TarFixtures.tinyArchive()
        val entry = testEntry(sha256 = httpTestSha256Hex(archive), sizeBytes = archive.size.toLong())
        val breakAt = archive.size / 2
        val staging = store.stagingDirectory()
        // The prefix on disk is not the archive's: only the digest can tell.
        seedPartial(staging, ByteArray(breakAt) { 0x55 }, archive.size.toLong())
        val opener = FakeOpener(serve(partialReply(archive, breakAt)))
        val result = refused(ModelInstaller(store, fetcherOf(opener), sink, usableSpace = { ROOM }).install(entry), "wrong bytes")
        assertEquals(ModelInstaller.Refusal.DIGEST_REFUSED, result.refusal)
        assertEquals("bytes=$breakAt-", opener.requests[0].header("Range"))
        assertEquals("the partial and its sidecar are gone", emptyList<String>(), stagedNames(staging))
    }

    // (g)
    private val mib = 1_048_576L
    private val archiveBytes = 1_000_000L
    private val prefixBytes = 400_000L
    private val unpackBytes = 80L * mib

    private fun bigEntry() = ModelEntry("tiny", ModelFamily.SHERPA_ONNX, "https://example.com/model", "0".repeat(64), 1, "Apache-2.0", false, sizeBytes = archiveBytes)

    /** Records what staging held when the fetch began, then fails so the install stops there. */
    private class SnapshotFetcher : ModelFetcher {
        var seen: List<String>? = null
        override fun fetchModel(entry: ModelEntry, stagingDir: File): ModelFetcher.Result {
            seen = stagedNames(stagingDir)
            return ModelFetcher.Result.Failed("scripted")
        }
    }

    private fun seededStore(): LocalModelStore {
        val store = LocalModelStore(tmp.newFolder())
        val staging = store.stagingDirectory()
        staging.mkdirs()
        Fixtures.createFileOfSize(partialOf(staging), prefixBytes)
        metaOf(staging).writeText("validator=$TEST_ETAG\ntotal=$archiveBytes\n")
        Fixtures.createFileOfSize(partialOf(staging, "other"), 300_000L)
        metaOf(staging, "other").writeText("validator=$TEST_ETAG\ntotal=999999\n")
        metaOf(staging, "ghost").writeText("validator=$TEST_ETAG\ntotal=5\n")
        return store
    }

    @Test
    fun `the sweep keeps the current model's partial and sidecar and clears every other one`() {
        val store = seededStore()
        val fetcher = SnapshotFetcher()
        ModelInstaller(store, fetcher, sink, usableSpace = { ROOM }).install(bigEntry())
        assertEquals(
            "at fetch time only the current model's partial and sidecar are left",
            listOf("tiny.download", "tiny.download.meta"),
            fetcher.seen,
        )
        assertEquals("the kept partial is untouched", prefixBytes, partialOf(store.stagingDirectory()).length())
    }

    @Test
    fun `the free-space check counts only the bytes still to come for a resumable partial`() {
        val remaining = archiveBytes - prefixBytes
        val fits = SnapshotFetcher()
        val passed = ModelInstaller(seededStore(), fits, sink, usableSpace = { remaining + unpackBytes }).install(bigEntry())
        assertEquals("exactly the remaining bytes pass the check", ModelInstaller.Refusal.FETCH_FAILED, refused(passed, "fits").refusal)
        assertTrue("the fetch ran", fits.seen != null)

        sink.lines.clear()
        val short = SnapshotFetcher()
        // The other model's stale 300,000 bytes are reclaimable, so one byte short of the need is that plus one.
        val result = ModelInstaller(seededStore(), short, sink, usableSpace = { remaining + unpackBytes - 300_001L }).install(bigEntry())
        assertEquals(ModelInstaller.Refusal.NO_SPACE, refused(result, "one byte short").refusal)
        assertEquals("no fetch once the check refuses", null, short.seen)
        assertTrue("the need named is the remaining bytes plus the unpack: ${sink.lines}", sink.lines.any { it.contains("need ${remaining + unpackBytes} bytes") })
    }

    @Test
    fun `a partial of the current model with no sidecar is swept like any stale partial`() {
        val store = LocalModelStore(tmp.newFolder())
        val staging = store.stagingDirectory()
        staging.mkdirs()
        Fixtures.createFileOfSize(partialOf(staging), prefixBytes)
        val fetcher = SnapshotFetcher()
        ModelInstaller(store, fetcher, sink, usableSpace = { archiveBytes + unpackBytes - prefixBytes }).install(bigEntry())
        assertEquals("the unresumable partial was swept and counted as room", emptyList<String>(), fetcher.seen)
    }
}
