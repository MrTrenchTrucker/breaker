package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An update of an installed model, step by step. Whatever step fails, the installed version still loads, and wherever
 * the process ends, the next start finds a whole model.
 */
class ModelInstallerUpdateTest : ModelSwapFixture() {

    /** Every step of an update that changes the disk; the two tables below walk through this list. */
    private val stepsOfAnUpdate: List<String> = listOf("download", "move the download into tiny.next", "sync model.archive", "sync .verified") +
        TINY_IN_ARCHIVE_ORDER.flatMap { listOf("write $it", "sync an unpacked file") } +
        listOf("rename the unpacked files") +
        TarFixtures.TINY_FILES.map { "measure $it" } +
        listOf("sync .unpacked-stamp.tmp", "put the stamp in its place") +
        listOf("rename tiny to tiny.old", "rename tiny.next to tiny", "remove tiny.old")

    private val afterTheSwap = "remove tiny.old"

    @Test
    fun `an update takes these steps in this order and leaves nothing in staging`() {
        val root = rootWithOld()
        val steps = Steps()
        val store = steps.store(root)
        val result = steps.installer(store, newBytes).install(update)
        assertEquals(ModelInstaller.InstallResult.Installed("tiny", newPin), result)
        assertEquals(stepsOfAnUpdate, steps.seen)
        assertEquals(newPin, loadedFrom(root, "after the update"))
        assertEquals(emptyList<String>(), stagingOf(root))
    }

    @Test
    fun `after every step that fails the installed version still loads`() {
        for ((index, step) in stepsOfAnUpdate.withIndex()) {
            val root = rootWithOld()
            val steps = Steps(at = index + 1)
            val store = steps.store(root)
            val sink = ArrayList<String>()
            val result = steps.installer(store, newBytes, sink).install(update)
            assertEquals("the step that failed", step, steps.seen[index])
            if (step == afterTheSwap) {
                assertEquals(step, ModelInstaller.InstallResult.Installed("tiny", newPin), result)
                assertEquals(newPin, loadedFrom(root, step))
                assertEquals("$step: the old version waits for the next install", listOf("tiny.old"), stagingOf(root))
            } else {
                assertTrue("$step: $result", result is ModelInstaller.InstallResult.Refused)
                assertFalse("$step: nothing of the new copy is left", refusedOf(result).leftOnDisk)
                assertEquals("$step: one line in the sink $sink", 1, sink.size)
                assertEquals("$step: on the store of the install", tinyPin, loadedFrom(root, step, store))
                assertEquals("$step: after a new start", tinyPin, loadedFrom(root, step))
                assertEquals("$step: staging", emptyList<String>(), stagingOf(root))
            }
            // And nothing that is left stands in the way of the next try.
            updateOn(LocalModelStore(root), step)
            assertEquals("$step: the next try", newPin, loadedFrom(root, step))
            assertEquals("$step: staging after the next try", emptyList<String>(), stagingOf(root))
        }
    }

    @Test
    fun `wherever the process ends the next start finds a whole model`() {
        for ((index, step) in stepsOfAnUpdate.withIndex()) {
            val root = rootWithOld()
            val steps = Steps(at = index + 1, kill = true)
            untilKilled(step) { steps.installer(steps.store(root), newBytes).install(update) }
            assertEquals("the step before which the process ended", step, steps.seen.last())
            val expected = if (step == afterTheSwap || step == "rename tiny.next to tiny") newPin else tinyPin
            assertEquals("the process ended before: $step", expected, loadedFrom(root, step))
            updateOn(LocalModelStore(root), step)
            assertEquals("$step: the next try", newPin, loadedFrom(root, step))
            assertEquals("$step: staging after the next try", emptyList<String>(), stagingOf(root))
        }
    }

    @Test
    fun `a first install that ends anywhere leaves no model or a whole one`() {
        val firstInstall = stepsOfAnUpdate - setOf("rename tiny to tiny.old", afterTheSwap)
        for ((index, step) in firstInstall.withIndex()) {
            val root = tmp.newFolder()
            val steps = Steps(at = index + 1, kill = true)
            untilKilled(step) { steps.installer(steps.store(root), newBytes).install(update) }
            assertEquals("the step before which the process ended", step, steps.seen.last())
            val next = LocalModelStore(root)
            if (step == "rename tiny.next to tiny") {
                assertEquals("only the rename was missing", newPin, loadedFrom(root, step))
            } else {
                assertFalse("$step: a copy that is not whole is no model", next.isInstalled("tiny"))
                assertEquals(step, ModelLoader.Refusal.NOT_INSTALLED, stampRefusedOf(loaderOn(next).load("tiny")).refusal)
            }
            updateOn(next, step)
            assertEquals("$step: the next try", newPin, loadedFrom(root, step))
            assertEquals("$step: staging after the next try", emptyList<String>(), stagingOf(root))
        }
    }

    @Test
    fun `an update that is stopped twice still ends with a whole model`() {
        val root = rootWithOld()
        val first = Steps(at = stepsOfAnUpdate.indexOf("rename tiny.next to tiny") + 1, kill = true)
        untilKilled("first stop") { first.installer(first.store(root), newBytes).install(update) }
        // The next start ends as well, right before it finishes the swap.
        val second = Steps(at = 1, kill = true)
        untilKilled("second stop") { second.store(root).isInstalled("tiny") }
        assertEquals(listOf("rename tiny.next to tiny"), second.seen)
        assertEquals(newPin, loadedFrom(root, "after two stops"))
    }

    @Test
    fun `when the new copy cannot be moved in and the old one cannot be put back both are kept`() {
        val root = rootWithOld()
        val store = LocalModelStore(root, rename = { from, to -> to.name != "tiny" && from.renameTo(to) })
        val sink = ArrayList<String>()
        val refused = refusedOf(Steps().installer(store, newBytes, sink).install(update))
        assertEquals(ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertEquals(ModelMessages.SAVE_FAILED, refused.detail)
        assertTrue(sink.single(), sink.single().contains("cannot swap the new copy of 'tiny' in"))
        assertEquals("nothing is deleted", listOf("tiny.next", "tiny.old"), stagingOf(root))
        assertEquals("the next start brings a whole one home", newPin, loadedFrom(root, "both renames failed"))
    }

    @Test
    fun `a stamp that cannot be written refuses the install with its own reason and says why in the sink`() {
        for (step in listOf("measure tokens.txt", "sync .unpacked-stamp.tmp", "put the stamp in its place")) {
            val root = rootWithOld()
            val steps = Steps(at = stepsOfAnUpdate.indexOf(step) + 1)
            val sink = ArrayList<String>()
            val refused = refusedOf(steps.installer(steps.store(root), newBytes, sink).install(update))
            assertEquals(step, ModelInstaller.Refusal.STAMP_WRITE_FAILED, refused.refusal)
            assertEquals(step, ModelMessages.MODEL_DOWNLOAD_FAILED, refused.detail)
            assertTrue("$step: ${sink.single()}", sink.single().contains("could not record the unpacked-file stamp for 'tiny'"))
            assertEquals(step, tinyPin, loadedFrom(root, step))
        }
    }

    @Test
    fun `a recognizer that is open on the old version is not touched by the update`() {
        val root = rootWithOld()
        val store = LocalModelStore(root)
        val engines = Engines()
        val loader = loaderOn(store, engines)
        stampReadyOf(loader.load("tiny"))
        updateOn(store)
        assertEquals("the update releases nothing", 0, engines.released)
        assertEquals("the next load opens the new version", newPin, stampReadyOf(loader.load("tiny")).model.digest)
        assertEquals("and only once", 2, engines.made)
    }

    private companion object {
        /** The four files in the order the archive lists them. */
        val TINY_IN_ARCHIVE_ORDER = listOf(
            "tokens.txt",
            "encoder-epoch-99-avg-1.int8.onnx",
            "decoder-epoch-99-avg-1.onnx",
            "joiner-epoch-99-avg-1.onnx",
        )
    }
}
