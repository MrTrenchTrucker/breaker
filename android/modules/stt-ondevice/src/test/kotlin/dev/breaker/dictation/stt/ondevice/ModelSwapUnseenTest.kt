package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelRegistry
import java.io.File
import java.io.IOException
import java.nio.file.FileSystemException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the app does when it cannot see whether a model is in its place: no other copy becomes spare because of it. And
 * what does count as seen: nothing can stand below a plain file.
 */
class ModelSwapUnseenTest : ModelSwapFixture() {

    private var failedLooks = 0

    private fun archiveIn(root: File) = File(root, "tiny/model.archive")

    private fun stampIn(root: File, copy: String) = File(root, ".staging/tiny.$copy/files/${UnpackedStamp.FILE_NAME}")

    /**
     * A store that cannot look at the installed archive any more from the moment a copy is moved into the model's
     * place. With [moves] false that move fails too.
     */
    private fun blindFromTheSwapOn(root: File, moves: Boolean): LocalModelStore {
        var blind = false
        return LocalModelStore(
            root,
            rename = { from, to ->
                if (to.name == "tiny") blind = true
                (moves || to.name != "tiny") && from.renameTo(to)
            },
            attributesOf = { file ->
                if (blind && file == archiveIn(root)) {
                    failedLooks++
                    throw IOException("the look at $file failed")
                }
                attributesOnDisk(file)
            },
        )
    }

    /** Neither copy could be moved into the model's place: both wait in staging and nothing is installed. */
    private fun rootWithBothWaiting(): File {
        val root = rootWithOld()
        val store = LocalModelStore(root, rename = { from, to -> to.name != "tiny" && from.renameTo(to) })
        refusedOf(Steps().installer(store, newBytes).install(update))
        assertEquals("fixture", listOf("tiny.next", "tiny.old"), stagingOf(root))
        assertFalse("fixture: nothing is installed", File(root, "tiny").exists())
        return root
    }

    @Test
    fun `an installed model that cannot be seen does not make the new copy spare`() {
        val root = rootWithOld()
        val refused = refusedOf(Steps().installer(blindFromTheSwapOn(root, moves = false), newBytes).install(update))
        assertEquals(ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertTrue("fixture: a look failed", failedLooks > 0)
        assertEquals("both copies stay", listOf("tiny.next", "tiny.old"), stagingOf(root))
        assertEquals("the next start brings the new one home", newPin, loadedFrom(root, "next start"))
    }

    @Test
    fun `an installed model that cannot be seen does not make the old copy spare`() {
        val root = rootWithOld()
        updateOn(blindFromTheSwapOn(root, moves = true))
        assertTrue("fixture: a look failed", failedLooks > 0)
        assertEquals("the old copy stays", listOf("tiny.old"), stagingOf(root))
        assertEquals(newPin, loadedFrom(root, "next start"))
        updateOn(LocalModelStore(root))
        assertEquals("the next install clears it", emptyList<String>(), stagingOf(root))
    }

    @Test
    fun `an old copy without a stamp comes home before a new one whose stamp says nothing`() {
        val root = rootWithBothWaiting()
        assertTrue(stampIn(root, "old").delete())
        stampIn(root, "next").writeText("")
        assertEquals("the version that was in use", tinyPin, loadedFrom(root, "next start"))
        assertEquals("and the new copy is not deleted", listOf("tiny.next"), stagingOf(root))
    }

    @Test
    fun `an archive that cannot be seen does not make a model not ready`() {
        val root = rootWithOld()
        for (record in listOf("tiny/.verified", "tiny/files/${UnpackedStamp.FILE_NAME}")) File(root, record).writeText("")
        val look = FailingLook(archiveIn(root), times = 1)
        val store = LocalModelStore(
            root,
            attributesOf = look,
            lookup = { id -> ModelRegistry.byId(id)?.copy(sizeBytes = tinyBytes.size + 1L) },
        )
        assertTrue("its size is not known", store.isExtracted("tiny"))
        assertEquals("fixture: the look failed", 1, look.failed)
        assertFalse("its size was seen, and it is another one", store.isExtracted("tiny"))
        assertTrue("the archive stays", archiveIn(root).isFile)
    }

    @Test
    fun `a name below a plain file is not there, whatever the phone calls that failure`() {
        val folder = tmp.newFolder()
        val plain = Fixtures.writeText(File(folder, "plain"), "x")
        val looks = FileLook { throw FileSystemException(it.path, null, "Not a directory") }
        assertTrue("below a plain file", looks.at(File(plain, "model.archive")) is Look.NotThere)
        assertTrue("the same failure in a folder says nothing", looks.at(File(folder, "model.archive")) is Look.NotKnown)
    }

    @Test
    fun `plain files where the copies wait do not block an install`() {
        val root = tmp.newFolder()
        for (copy in listOf("next", "old")) Fixtures.writeText(File(root, ".staging/tiny.$copy"), "a plain file")
        val store = LocalModelStore(
            root,
            attributesOf = { file ->
                if (file.parentFile?.isFile == true) throw FileSystemException(file.path, null, "Not a directory")
                attributesOnDisk(file)
            },
        )
        updateOn(store, "plain files in staging")
        assertEquals(newPin, loadedFrom(root, "after the install", store))
        assertEquals(emptyList<String>(), stagingOf(root))
    }
}
