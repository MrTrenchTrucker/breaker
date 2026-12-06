package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * The keyword model goes through the same installer as a speech model (issue #16): an entry with the keyword id
 * and no files or limits of its own is unpacked with the keyword profile, and the keyword loader then answers
 * Ready. An archive that does not match its pin is refused and leaves nothing the loader would accept. The
 * archive here is a made-up one with the shape of the real keyword archive (a top folder, the four files the
 * profile writes, and two files it must skip).
 */
class KeywordModelInstallTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var store: LocalModelStore

    private val top = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01/"
    private val written = listOf(
        "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
        "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        "tokens.txt",
    )
    private val skipped = listOf("encoder-epoch-12-avg-2-chunk-16-left-64.onnx", "bpe.model")

    private val archive: ByteArray = TarFixtures.bz2(
        TarFixtures.archiveOf(
            listOf(TarFixtures.dir(top)) +
                (written + skipped).map { TarFixtures.file(top + it, TarFixtures.contentOf(it, 64)) },
        ),
    )

    @Before
    fun setUp() {
        store = LocalModelStore(tmp.newFolder("models"))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class BytesFetcher(private val bytes: ByteArray) : ModelFetcher {
        var requests = 0

        override fun fetchModel(entry: ModelEntry, stagingDir: File): ModelFetcher.Result {
            requests++
            val file = File(stagingDir, entry.id + DOWNLOAD_SUFFIX)
            file.writeBytes(bytes)
            return ModelFetcher.Result.Fetched(file)
        }
    }

    /** A keyword entry as the registry gives it: no files, no limits, pinned by sha256 and byte size. */
    private fun keywordEntry(pin: String, sizeBytes: Long): ModelEntry =
        ModelEntry(KEYWORD_MODEL_ID, ModelFamily.SHERPA_ONNX, "https://example.com/kws", pin, 1, "Apache-2.0", false, sizeBytes = sizeBytes)

    private fun loader(entry: ModelEntry): KeywordModelLoader =
        KeywordModelLoader(store, lookup = { id -> if (id == KEYWORD_MODEL_ID) entry else null })

    @Test
    fun `the keyword entry installs with the keyword profile and the keyword loader then answers ready`() {
        val entry = keywordEntry(sha256Hex(archive), archive.size.toLong())
        val fetcher = BytesFetcher(archive)
        val result = ModelInstaller(store, fetcher, usableSpace = { Long.MAX_VALUE }, lookup = { null }).install(entry)
        assertTrue("stt-ondevice keyword install: expected Installed but got $result", result is ModelInstaller.InstallResult.Installed)
        assertEquals("stt-ondevice keyword install: one request for the archive", 1, fetcher.requests)
        val unpacked = store.extractedDirectory(KEYWORD_MODEL_ID)
        assertEquals("stt-ondevice keyword install: only the four profile files are written (beside the install stamp)", written.sorted(), unpacked.list()?.filter { !it.startsWith(".") }?.sorted())
        assertTrue("stt-ondevice keyword install: the store answers extracted", store.isExtracted(KEYWORD_MODEL_ID))
        val loaded = loader(entry).load()
        assertTrue("stt-ondevice keyword install: the loader answers Ready after the install, got $loaded", loaded is KeywordLoad.Ready)
    }

    @Test
    fun `an archive that does not match its pin is refused and the loader still refuses`() {
        val flipped = archive.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val entry = keywordEntry(sha256Hex(archive), archive.size.toLong())
        val result = ModelInstaller(store, BytesFetcher(flipped), usableSpace = { Long.MAX_VALUE }, lookup = { null }).install(entry)
        assertTrue("stt-ondevice keyword install: a flipped byte must be refused, got $result", result is ModelInstaller.InstallResult.Refused)
        assertFalse("stt-ondevice keyword install: nothing is left installed", store.isInstalled(KEYWORD_MODEL_ID))
        assertTrue("stt-ondevice keyword install: the loader refuses", loader(entry).load() is KeywordLoad.Refused)
    }
}
