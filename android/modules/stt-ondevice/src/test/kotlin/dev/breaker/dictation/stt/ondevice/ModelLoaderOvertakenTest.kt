package dev.breaker.dictation.stt.ondevice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A load that an update overtakes: the load has read something of the old copy, the update puts the new one in its
 * place, and the load goes on. Nothing of the new copy is deleted or written over, and the load starts once more.
 * The seams run the update in the middle of the load, so no test needs a second thread for it.
 */
class ModelLoaderOvertakenTest : ModelSwapFixture() {

    private val sink = ArrayList<String>()

    /** Lets [action] run at its first call only. */
    private class Once(private val action: () -> Unit) {
        var ran = false

        fun run() {
            if (!ran) {
                ran = true
                action()
            }
        }
    }

    private fun loader(
        store: LocalModelStore,
        engines: Engines = Engines(),
        verify: (File, String, Long) -> ModelIntegrity.Verdict = { file, pin, bytes -> ModelIntegrity.verify(file, pin, bytes) },
        digestOf: (File) -> String? = ModelIntegrity::sha256,
    ) = ModelLoader(store, engines, { if (it == "tiny") entry() else null }, ModelDebugSink { sink.add(it) }, verify, digestOf)

    private fun stamp(root: File) = File(root, "tiny/files/${UnpackedStamp.FILE_NAME}")

    /** The old copy with other modified times, so that a load hashes the four files. */
    private fun rootThatNeedsHashes(): File {
        val root = rootWithOld()
        for (name in TarFixtures.TINY_FILES) assertTrue(File(root, "tiny/files/$name").setLastModified(1_000_000L))
        return root
    }

    private fun assertNewCopyLoaded(root: File, result: ModelLoader.LoadResult, label: String) {
        assertEquals("$label: the load answers with the new copy", newPin, stampReadyOf(result).model.digest)
        assertWhole(LocalModelStore(root), newPin, label)
        assertEquals("$label: the next load", newPin, loadedFrom(root, label))
    }

    @Test
    fun `a new file is not deleted because it differs from the old stamp`() {
        val root = rootThatNeedsHashes()
        val store = LocalModelStore(root)
        val update = Once { updateOn(store) }
        val result = loader(store, digestOf = { update.run(); ModelIntegrity.sha256(it) }).load("tiny")
        assertTrue("fixture: the update ran inside the load", update.ran)
        assertNewCopyLoaded(root, result, "hash of a new file")
    }

    @Test
    fun `a new copy is not deleted because its archive differs from the pin`() {
        val root = rootWithOld()
        assertTrue(stamp(root).delete())
        val store = LocalModelStore(root)
        val update = Once { updateOn(store) }
        val check: (File, String, Long) -> ModelIntegrity.Verdict = { file, pin, bytes ->
            update.run()
            // What is hashed is the new archive; its marker is put out of reach, so nothing explains the digest.
            File(file.parentFile, LocalModelStore.VERIFIED_FILE).delete()
            ModelIntegrity.verify(file, pin, bytes)
        }
        val result = loader(store, verify = check).load("tiny")
        assertTrue("fixture: the update ran inside the load", update.ran)
        assertNewCopyLoaded(root, result, "check of the new archive")
    }

    @Test
    fun `the old digest is not written into the new copy after an archive check`() {
        val root = rootWithOld()
        assertTrue(stamp(root).delete())
        val store = LocalModelStore(root)
        val update = Once { updateOn(store) }
        val check: (File, String, Long) -> ModelIntegrity.Verdict = { file, pin, bytes ->
            ModelIntegrity.verify(file, pin, bytes).also { update.run() }
        }
        assertNewCopyLoaded(root, loader(store, verify = check).load("tiny"), "first stamp")
    }

    @Test
    fun `the old stamp is not written into the new copy after a hash of the files`() {
        val root = rootThatNeedsHashes()
        val store = LocalModelStore(root)
        var hashed = 0
        val update = Once { updateOn(store) }
        // The four old files match; the update comes in right after the last of them.
        val digestOf: (File) -> String? = { file ->
            hashed++
            ModelIntegrity.sha256(file).also { if (hashed == TarFixtures.TINY_FILES.size) update.run() }
        }
        assertNewCopyLoaded(root, loader(store, digestOf = digestOf).load("tiny"), "refreshed stamp")
    }

    @Test
    fun `an engine that opened while the copies changed places is released and opened again`() {
        val root = rootWithOld()
        val store = LocalModelStore(root)
        val engines = Engines()
        val update = Once { updateOn(store) }
        engines.whileOpening = { update.run() }
        assertNewCopyLoaded(root, loader(store, engines).load("tiny"), "engine")
        assertEquals("two engines were opened", 2, engines.made)
        assertEquals("and the first one was released", 1, engines.released)
    }

    @Test
    fun `an update through another store object is noticed as well`() {
        val root = rootWithOld()
        val engines = Engines()
        val update = Once { updateOn(LocalModelStore(File(root, "../${root.name}"))) }
        engines.whileOpening = { update.run() }
        assertNewCopyLoaded(root, loader(LocalModelStore(root), engines).load("tiny"), "another store object")
        assertEquals(1, engines.released)
    }

    @Test
    fun `a load that is overtaken twice refuses and deletes nothing`() {
        val root = rootWithOld()
        val store = LocalModelStore(root)
        val engines = Engines()
        engines.whileOpening = { updateOn(store) }
        val refused = stampRefusedOf(loader(store, engines).load("tiny"))
        assertEquals(ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
        assertEquals(ModelMessages.ENGINE_COULD_NOT_START, refused.detail)
        assertFalse(refused.leftOnDisk)
        assertEquals("one repeat only", 2, engines.made)
        assertEquals("no engine is left open", 2, engines.released)
        assertTrue(sink.single(), sink.single().contains("model 'tiny' was replaced again while it was loading"))
        assertEquals("and the model is there", newPin, loadedFrom(root, "after two updates"))
    }

    @Test
    fun `an update of another model does not repeat a load`() {
        val root = rootWithOld()
        val store = LocalModelStore(root)
        val engines = Engines()
        engines.whileOpening = { installedOf(run(tinyBytes, store, id = "small")) }
        val ready = stampReadyOf(loader(store, engines).load("tiny"))
        assertEquals(tinyPin, ready.model.digest)
        assertEquals(1, engines.made)
    }

    @Test(timeout = 60_000)
    fun `two store objects on one folder never move copies at the same time`() {
        val root = rootWithOld()
        val renames = ArrayList<String>()
        val asking = LocalModelStore(root, rename = { from, to -> renames.add("${from.name} to ${to.name}"); from.renameTo(to) })
        assertTrue("fixture: the store answers", asking.isInstalled("tiny"))
        var answer: Boolean? = null
        val question = Thread { answer = asking.isInstalled("tiny") }
        val updating = LocalModelStore(
            root,
            rename = { from, to ->
                if (from.name == "tiny.next") {
                    // Nothing is installed at this moment. The question waits for the lock, or it answers without it.
                    question.start()
                    while (question.state != Thread.State.BLOCKED && question.state != Thread.State.TERMINATED) Thread.`yield`()
                }
                from.renameTo(to)
            },
        )
        updateOn(updating)
        question.join()
        assertEquals("the question waited until the new copy was in its place", true, answer)
        assertEquals("and moved nothing itself", emptyList<String>(), renames)
        assertEquals(newPin, loadedFrom(root, "after both"))
    }
}
