package dev.breaker.dictation.stt.ondevice

import dev.breaker.dictation.core.model.SttError
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A model that can never load again is not called ready, so that the app offers its download: both records beside it are
 * spent and the archive has another size than the registry pins. The copy itself stays until a new one takes its place.
 */
class LocalModelStoreSpentRecordsTest : ModelSwapFixture() {

    private class Left(val name: String, val leave: (File) -> Unit)

    private val good = Left("good") {}
    private val missing = Left("missing") { assertTrue(it.delete()) }
    private val empty = Left("empty") { it.writeText("") }
    private val damaged = Left("damaged") { it.writeText(it.readText().take(30)) }
    private val notReadable = Left("not readable") { assertTrue(it.delete() && it.mkdir()) }

    /** The first version is installed and the registry pins [pinnedBytes]. */
    private fun storeWith(stamp: Left, marker: Left, pinnedBytes: Long = tinyBytes.size + 1L): LocalModelStore {
        val root = rootWithOld()
        stamp.leave(File(root, "tiny/files/${UnpackedStamp.FILE_NAME}"))
        marker.leave(File(root, "tiny/.verified"))
        return storeOn(root, pinnedBytes)
    }

    private fun storeOn(root: File, pinnedBytes: Long) =
        LocalModelStore(root, lookup = { id -> ModelRegistry.byId(id)?.copy(sizeBytes = pinnedBytes) })

    private fun rootOf(store: LocalModelStore): File = checkNotNull(store.directoryFor("tiny").parentFile)

    private fun bytesOf(store: LocalModelStore): Map<String, List<Byte>> =
        store.directoryFor("tiny").walkTopDown().filter { it.isFile }.associate { it.name to it.readBytes().toList() }

    private fun loaderOf(store: LocalModelStore, pinnedBytes: Long = tinyBytes.size + 1L) =
        ModelLoader(store, Engines(), { entry(pin = Fixtures.OTHER_PIN, sizeBytes = pinnedBytes) })

    @Test
    fun `only spent records and another size make a model not ready`() {
        val states = listOf(good, missing, empty, damaged, notReadable)
        for (stamp in states) for (marker in states) {
            val label = "stamp ${stamp.name}, marker ${marker.name}"
            val spent = listOf(stamp, marker).any { it === empty || it === damaged } &&
                listOf(stamp, marker).none { it === good || it === notReadable }
            val store = storeWith(stamp, marker)
            val before = bytesOf(store)
            assertEquals(label, !spent, store.isExtracted("tiny"))
            assertTrue("$label: the archive is still the installed one", store.isInstalled("tiny"))
            assertEquals("$label: the question touches nothing", before, bytesOf(store))
            assertTrue("$label: a size that fits the pin is judged by the archive", storeWith(stamp, marker, tinyBytes.size.toLong()).isExtracted("tiny"))
        }
    }

    @Test
    fun `a take on such a model says that the model is missing and nothing about the audio`() {
        val store = storeWith(damaged, empty)
        val before = bytesOf(store)
        val refused = stampRefusedOf(loaderOf(store).load("tiny"))
        assertEquals(ModelLoader.Refusal.NOT_INSTALLED, refused.refusal)
        assertFalse("nothing was to be deleted", refused.leftOnDisk)
        assertEquals("byte for byte as before", before, bytesOf(store))
        val answer = mapRefusal("tiny", refused)
        assertEquals(ErrorMapping.noModelInstalled("tiny"), answer)
        assertEquals(SttError.LOCAL_MODEL_MISSING, answer.error)
    }

    @Test
    fun `a size that fits the pin and a hash that does not is refused and kept`() {
        val pinned = tinyBytes.size.toLong()
        val store = storeWith(damaged, damaged, pinned)
        val before = bytesOf(store)
        val refused = stampRefusedOf(loaderOf(store, pinned).load("tiny"))
        assertEquals(ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
        assertEquals(before, bytesOf(store))
    }

    @Test
    fun `a download over such a copy puts a whole one in its place`() {
        val store = storeWith(damaged, damaged)
        updateOn(store)
        assertTrue(store.isExtracted("tiny"))
        assertEquals(newPin, loadedFrom(rootOf(store), "after the download", store))
        assertEquals(emptyList<String>(), stagingOf(rootOf(store)))
    }

    @Test
    fun `a download with too little space says so and leaves such a copy as it is`() {
        val store = storeWith(damaged, damaged)
        val before = bytesOf(store)
        val fetcher = ArchiveFetcher(newBytes)
        val refused = refusedOf(ModelInstaller(store, fetcher, usableSpace = { newBytes.size.toLong() }).install(update))
        assertEquals(ModelInstaller.Refusal.NO_SPACE, refused.refusal)
        assertEquals(ModelMessages.DOWNLOAD_NO_SPACE, refused.detail)
        assertEquals("nothing is fetched", 0, fetcher.modelFetches)
        assertEquals(before, bytesOf(store))
    }

    @Test
    fun `the model of the voice phrases is asked the same question`() {
        for ((left, ready) in listOf(damaged to false, good to true, missing to true)) {
            val store = LocalModelStore(tmp.newFolder())
            Fixtures.writeBytes(store.archiveFile(KEYWORD_MODEL_ID), tinyBytes)
            Fixtures.seedExtracted(store, KEYWORD_MODEL_ID)
            store.markVerified(KEYWORD_MODEL_ID, tinyPin)
            left.leave(File(store.directoryFor(KEYWORD_MODEL_ID), ".verified"))
            assertTrue("fixture: the archive is there", store.isInstalled(KEYWORD_MODEL_ID))
            assertEquals("marker ${left.name}", ready, store.isExtracted(KEYWORD_MODEL_ID))
        }
    }
}
