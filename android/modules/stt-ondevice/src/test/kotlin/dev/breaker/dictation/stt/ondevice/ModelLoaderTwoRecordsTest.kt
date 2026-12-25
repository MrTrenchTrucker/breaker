package dev.breaker.dictation.stt.ondevice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The stamp and the verified marker name two different digests. The archive counts as the installed one when it has
 * either of them, whichever record that is. The registry pins a third digest, so only a record can prove it.
 */
class ModelLoaderTwoRecordsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val id = StampFixture.MODEL

    /** A digest no archive of these tests has. */
    private val strange = Fixtures.VALID_PIN

    /** An installed model whose stamp, over other file names than the registry's, holds [stamped] and whose marker [marked]. */
    private fun installed(stamped: String, marked: String): LocalModelStore {
        val store = LocalModelStore(tmp.newFolder())
        seedStampArchive(store)
        seedStampUnpacked(store)
        File(store.directoryFor(id), LocalModelStore.VERIFIED_FILE).writeText(marked)
        val names = listOf("e.onnx", "d.onnx", "j.onnx", "t.txt")
        for (name in names) Fixtures.writeText(unpackedFileOf(store, name), "content of $name")
        val stamp = UnpackedStamp.measure(store.extractedDirectory(id), names, stamped) { ModelIntegrity.sha256(it) }
        stampFileOf(store).writeText(checkNotNull(stamp).encode())
        return store
    }

    private fun load(store: LocalModelStore): ModelLoader.LoadResult {
        val pinned = StampFixture.ENTRY.copy(sha256 = Fixtures.OTHER_PIN)
        return ModelLoader(store, StampFactory(StampCalls()), { if (it == id) pinned else null }).load(id)
    }

    @Test
    fun `an archive is proven by either record when the two name different digests`() {
        val stores = mapOf(
            "the marker names it" to installed(stamped = strange, marked = StampFixture.DIGEST),
            "the stamp names it" to installed(stamped = StampFixture.DIGEST, marked = strange),
        )
        for ((label, store) in stores) {
            assertEquals(label, StampFixture.DIGEST, stampReadyOf(load(store)).model.digest)
            assertTrue("$label: the archive stays", store.archiveFile(id).isFile)
            for (name in StampFixture.FILES) assertTrue("$label: $name stays", unpackedFileOf(store, name).isFile)
            assertEquals("$label: the stamp holds it now", StampFixture.DIGEST, store.installedDigest(id))
        }
    }

    @Test
    fun `an archive that neither of two whole records names is deleted`() {
        val store = installed(stamped = strange, marked = strange)
        assertEquals(ModelLoader.Refusal.VERIFICATION_REFUSED, stampRefusedOf(load(store)).refusal)
        assertFalse(store.directoryFor(id).exists())
    }
}
