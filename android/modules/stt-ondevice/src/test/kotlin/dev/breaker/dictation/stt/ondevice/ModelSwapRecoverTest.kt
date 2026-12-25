package dev.breaker.dictation.stt.ondevice

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the next start of the app makes of the copies an unfinished swap left in staging. */
class ModelSwapRecoverTest : ModelSwapFixture() {

    private class Damage(val label: String, val action: (File) -> Unit)

    private fun home(root: File) = File(root, "tiny")

    private fun staged(root: File, suffix: String) = File(root, ".staging/tiny.$suffix")

    /** The first version waits in `tiny.old`, a whole second version in `tiny.next`, and nothing is installed. */
    private fun rootBetweenTheRenames(): File {
        val root = rootWithOld()
        val steps = Steps(at = STEP_OF_THE_SECOND_RENAME, kill = true)
        untilKilled("second rename") { steps.installer(steps.store(root), newBytes).install(update) }
        assertEquals("fixture: the step", "rename tiny.next to tiny", steps.seen.last())
        assertFalse("fixture: nothing is installed", home(root).exists())
        assertEquals("fixture: staging", listOf("tiny.next", "tiny.old"), stagingOf(root))
        return root
    }

    @Test
    fun `the question whether a model is installed finishes the swap and a load clears nothing away`() {
        val root = rootBetweenTheRenames()
        assertTrue(LocalModelStore(root).isInstalled("tiny"))
        assertEquals(newPin, loadedFrom(root, "after the question"))
        assertEquals("only an install clears the old copy away", listOf("tiny.old"), stagingOf(root))
    }

    @Test
    fun `a load alone finishes the swap too`() {
        val root = rootBetweenTheRenames()
        val engines = Engines()
        assertEquals(newPin, stampReadyOf(loaderOn(LocalModelStore(root), engines).load("tiny")).model.digest)
        assertEquals("the swap was finished before anything was opened", 1, engines.made)
        assertEquals(listOf("tiny.old"), stagingOf(root))
    }

    @Test
    fun `when the new copy is not whole the old one comes back`() {
        val damages = listOf(
            Damage("no stamp") { File(it, "files/${UnpackedStamp.FILE_NAME}").delete() },
            Damage("a file is missing") { File(it, "files/tokens.txt").delete() },
            Damage("a file is cut") { File(it, "files/tokens.txt").writeText("cut") },
            Damage("no archive") { File(it, "model.archive").delete() },
            Damage("an empty archive") { File(it, "model.archive").writeBytes(ByteArray(0)) },
            Damage("nothing in it") { copy -> copy.listFiles()!!.forEach { it.deleteRecursively() } },
        )
        for (damage in damages) {
            val label = damage.label
            val root = rootBetweenTheRenames()
            damage.action(staged(root, "next"))
            assertEquals(label, tinyPin, loadedFrom(root, label))
            updateOn(LocalModelStore(root), label)
            assertEquals("$label: the next try", newPin, loadedFrom(root, label))
        }
    }

    @Test
    fun `a copy that is not whole and has no old one beside it is left alone and is no model`() {
        val root = rootBetweenTheRenames()
        assertTrue(staged(root, "old").deleteRecursively())
        assertTrue(File(staged(root, "next"), "files/tokens.txt").delete())
        val store = LocalModelStore(root)
        assertFalse(store.isInstalled("tiny"))
        assertEquals(ModelLoader.Refusal.NOT_INSTALLED, stampRefusedOf(loaderOn(store).load("tiny")).refusal)
        assertEquals("a load deletes nothing, an install may be at work", listOf("tiny.next"), stagingOf(root))
    }

    @Test
    fun `a folder without an archive in the model's place does not hide the copy that waits`() {
        for (leftover in listOf("an empty folder", "an empty archive", "files only")) {
            val root = rootBetweenTheRenames()
            when (leftover) {
                "an empty folder" -> assertTrue(home(root).mkdirs())
                "an empty archive" -> Fixtures.writeText(File(home(root), "model.archive"), "")
                else -> Fixtures.writeText(File(home(root), "files/tokens.txt"), "of an earlier copy")
            }
            assertEquals(leftover, newPin, loadedFrom(root, leftover))
        }
    }

    @Test
    fun `an archive an earlier version of the app moved aside comes back to its files`() {
        val root = rootWithOld()
        assertTrue(File(home(root), "model.archive").renameTo(staged(root, "backup")))
        assertEquals("the archive is home again", tinyPin, loadedFrom(root, "backup"))
        assertEquals(emptyList<String>(), stagingOf(root))
    }

    @Test
    fun `an empty backup or one without unpacked files brings nothing back`() {
        val empty = rootWithOld()
        assertTrue(File(home(empty), "model.archive").delete())
        Fixtures.writeText(staged(empty, "backup"), "")
        assertFalse("an empty backup is no archive", LocalModelStore(empty).isInstalled("tiny"))

        val alone = tmp.newFolder()
        Fixtures.writeBytes(staged(alone, "backup"), tinyBytes)
        assertFalse("a backup alone is no model", LocalModelStore(alone).isInstalled("tiny"))
        assertTrue("and it stays", staged(alone, "backup").isFile)
    }

    @Test
    fun `when nothing can be moved home an install refuses and deletes neither copy`() {
        val root = rootBetweenTheRenames()
        val stuck = LocalModelStore(root, rename = { _, _ -> false })
        assertFalse(stuck.isInstalled("tiny"))
        val sink = ArrayList<String>()
        val steps = Steps()
        val refused = refusedOf(steps.installer(stuck, newBytes, sink).install(update))
        assertEquals(ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertEquals(ModelMessages.SAVE_FAILED, refused.detail)
        assertTrue(sink.single(), sink.single().contains("cannot tell whether 'tiny' is installed, or cannot bring the waiting copy home"))
        assertEquals("nothing is downloaded", emptyList<String>(), steps.seen)
        assertEquals("both copies stay", listOf("tiny.next", "tiny.old"), stagingOf(root))
        assertEquals(newPin, loadedFrom(root, "once renames work again"))
    }

    @Test
    fun `an install whose new copy a load already brought home is done`() {
        val root = rootBetweenTheRenames()
        val store = LocalModelStore(root)
        assertTrue(store.isInstalled("tiny"))
        assertTrue("the install finds its own copy in place", store.swap.swapIn("tiny", newPin))
        assertFalse("another copy in place is not its own", store.swap.swapIn("tiny", tinyPin))
        assertEquals(newPin, loadedFrom(root, "after both"))
    }

    @Test
    fun `the user's delete takes the waiting copies along so that nothing comes back`() {
        val root = rootBetweenTheRenames()
        assertTrue(home(root).mkdirs())
        assertTrue(LocalModelStore(root).delete("tiny"))
        assertEquals(emptyList<String>(), stagingOf(root))
        assertFalse(LocalModelStore(root).isInstalled("tiny"))
        assertNull(LocalModelStore(root).installedDigest("tiny"))
    }

    @Test
    fun `a delete that stops on the way does not let an archive an earlier version moved aside come back`() {
        for (at in 1..2) {
            val root = rootWithOld()
            Fixtures.writeBytes(staged(root, "backup"), newBytes)
            val steps = Steps(at = at, kill = true)
            untilKilled("delete, step $at") { steps.store(root).delete("tiny") }
            assertEquals("step $at: the files go before the archive", listOf("remove files", "remove tiny").take(at), steps.seen)
            // Whatever the delete left of the archive is taken away by hand: the files it would come back to are what counts.
            File(home(root), "model.archive").delete()
            if (at == 2) assertFalse("step $at: the moved archive stays where it is", LocalModelStore(root).isInstalled("tiny"))
        }
        val root = rootWithOld()
        Fixtures.writeBytes(staged(root, "backup"), newBytes)
        assertTrue(LocalModelStore(root).delete("tiny"))
        assertFalse("after a whole delete too", LocalModelStore(root).isInstalled("tiny"))
    }

    @Test
    fun `a new copy a delete has cut is not swapped in`() {
        val root = rootWithOld()
        val store = LocalModelStore(root)
        // The delete took the archive while the unpack made its folder anew.
        val cutting = ModelExtractor(
            usableSpace = { Long.MAX_VALUE },
            rename = { from, to -> from.renameTo(to).also { assertTrue(File(to.parentFile, "model.archive").delete()) } },
        )
        val installer = ModelInstaller(store, ArchiveFetcher(newBytes), extractor = cutting, usableSpace = { Long.MAX_VALUE })
        val refused = refusedOf(installer.install(update))
        assertEquals(ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertEquals("the installed version still loads", tinyPin, loadedFrom(root, "cut copy", store))
        assertEquals(emptyList<String>(), stagingOf(root))
    }

    @Test
    fun `a delete that stops on the way leaves the installed model and nothing that comes back later`() {
        val root = rootWithOld()
        Fixtures.writeText(File(staged(root, "old"), "model.archive"), "an older copy")
        for (at in 1..2) {
            val steps = Steps(at = at, kill = true)
            untilKilled("delete, step $at") { steps.store(root).delete("tiny") }
            assertEquals("step $at", tinyPin, loadedFrom(root, "delete, step $at"))
        }
        assertEquals("the waiting copy went first", emptyList<String>(), stagingOf(root))
    }

    @Test
    fun `a delete says no when a copy stays that would come back`() {
        val root = rootBetweenTheRenames()
        assertTrue(home(root).mkdirs())
        val store = LocalModelStore(root, remove = { it.name != "tiny.old" && it.deleteRecursively() })
        assertFalse(store.delete("tiny"))
        assertEquals(listOf("tiny.old"), stagingOf(root))
    }

    @Test
    fun `a left copy whose delete throws does not keep the installed model`() {
        for (stuck in listOf("next", "old")) {
            val root = rootWithOld()
            for (left in listOf("next", "old")) Fixtures.writeText(File(staged(root, left), "model.archive"), "a left copy")
            var thrown = 0
            val store = LocalModelStore(root, remove = { folder ->
                if (folder == staged(root, stuck)) {
                    thrown++
                    throw IllegalStateException("cannot delete ${folder.name}")
                }
                folder.deleteRecursively()
            })
            val answer = try {
                store.delete("tiny")
            } catch (e: IllegalStateException) {
                throw AssertionError("tiny.$stuck: the throw ended the delete", e)
            }
            assertEquals("fixture: the delete of tiny.$stuck threw", 1, thrown)
            assertFalse("tiny.$stuck: the installed model is gone", home(root).exists())
            assertEquals("tiny.$stuck: only this copy is left", listOf("tiny.$stuck"), stagingOf(root))
            assertFalse("tiny.$stuck: the answer says that something is left", answer)
        }
    }

    @Test
    fun `an unsafe id moves nothing and deletes nothing`() {
        val root = rootBetweenTheRenames()
        val store = LocalModelStore(root)
        for (id in listOf("../tiny", ".staging", "", "tiny/x")) {
            assertFalse(id, store.isInstalled(id))
            assertFalse(id, store.delete(id))
            store.recoverSwap(id)
        }
        assertEquals(listOf("tiny.next", "tiny.old"), stagingOf(root))
    }

    @Test
    fun `an old copy is only dropped when a model is in its place`() {
        val root = rootBetweenTheRenames()
        val store = LocalModelStore(root)
        store.swap.dropOld("tiny")
        assertEquals("nothing is installed, so it stays", listOf("tiny.next", "tiny.old"), stagingOf(root))
        assertTrue(store.isInstalled("tiny"))
        store.swap.dropOld("tiny")
        assertEquals(emptyList<String>(), stagingOf(root))
        assertArrayEquals(newBytes, store.archiveFile("tiny").readBytes())
    }

    private companion object {
        /** Download, move, two syncs, four files written and synced, their rename, four measured, the stamp's two steps, one rename. */
        const val STEP_OF_THE_SECOND_RENAME = 21
    }
}
