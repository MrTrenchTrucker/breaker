package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A re-install whose removal of the earlier model fails PART WAY: the remove function deletes one file and then
 * answers false, which is what `File.deleteRecursively` does when one deletion fails. The earlier model is out of
 * its place by then, so the new model is whole and loads, and what is left of the earlier one goes at the next
 * install.
 *
 * `ModelInstallerRemoveRollbackTest` pins a removal refused outright (`remove = { false }`, nothing deleted).
 */
class ModelInstallerPartwayRemovalTest : ModelInstallerUnpackFixture() {

    private object IdleRecognizer : SherpaRecognizer {
        override fun decode(pcm: FloatArray, sampleRateHz: Int): SherpaTranscript = SherpaTranscript("", emptyList(), "en")

        override fun release() {}
    }

    private val second = TarFixtures.tinyArchive { name -> TarFixtures.contentOf("v2-$name", 48) }

    private val stagedPath = ".staging/model.archive"

    private val backupPath = ".staging/tiny" + LocalModelStore.BACKUP_SUFFIX

    private val oldPath = ".staging/tiny.old"

    /**
     * A remove function that deletes one unpacked name and then fails, once. Later calls remove the
     * whole directory, so the next install can clear the rest. [archiveAtRemoval] records the bytes of
     * the installed archive at the moment the removal runs.
     */
    private fun partwayRemoval(
        probe: LocalModelStore,
        archiveAtRemoval: MutableList<ByteArray>,
        deleted: MutableList<String>,
    ): (File) -> Boolean {
        var calls = 0
        return { dir ->
            calls++
            if (calls == 1) {
                archiveAtRemoval.add(probe.archiveFile("tiny").readBytes())
                val victim = TarFixtures.TINY_FILES.first { File(dir, "files/$it").isFile }
                deleted.add(victim)
                assertTrue("fixture: the part-way removal deletes one file", File(dir, "files/$victim").delete())
                false
            } else {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun `a removal that deletes one file and then fails leaves the new model whole and the rest for the next install`() {
        val root = tmp.newFolder()
        val discarded = ArrayList<File>()
        val archiveAtRemoval = ArrayList<ByteArray>()
        val deleted = ArrayList<String>()
        val probe = LocalModelStore(root)
        val store = LocalModelStore(
            root,
            remove = partwayRemoval(probe, archiveAtRemoval, deleted),
            discard = { file ->
                discarded.add(file)
                file.delete()
            },
        )
        installedOf(run(tinyBytes, store))
        assertTrue("fixture: the earlier install unpacked", store.isExtracted("tiny"))
        assertTrue("fixture: a first install asks for no removal", archiveAtRemoval.isEmpty())

        val sink = ArrayList<String>()
        installedOf(run(second, store, sink = sink))

        assertEquals("no debug line", emptyList<String>(), sink)
        assertArrayEquals("the new archive is in place", second, store.archiveFile("tiny").readBytes())
        assertFilesHold(store, TarFixtures.TINY_FILES, withStamp = true) { TarFixtures.contentOf("v2-$it", 48) }

        // What is left is the earlier model without one name, outside the place a load looks at.
        assertEquals("exactly one name was deleted", 1, deleted.size)
        val expected = (TarFixtures.TINY_FILES - deleted.single()) + UnpackedStamp.FILE_NAME
        assertEquals(
            "the earlier files hold the three surviving names and the stamp",
            expected.sorted(),
            File(root, "$oldPath/files").list()!!.sorted(),
        )

        val created = ArrayList<SherpaModel>()
        val factory = SherpaRecognizerFactory { model ->
            created.add(model)
            IdleRecognizer
        }
        val loader = ModelLoader(store, factory, { if (it == "tiny") entry() else null })
        val loaded = loader.load("tiny")
        assertTrue("loaded: $loaded", loaded is ModelLoader.LoadResult.Ready)
        assertEquals(store.extractedDirectory("tiny"), (loaded as ModelLoader.LoadResult.Ready).model.directory)
        assertEquals(1, created.size)

        assertEquals("nothing was discarded", emptyList<File>(), discarded)
        assertFalse("the staged path is empty", File(root, stagedPath).exists())
        assertFalse("no backup is left behind", File(root, backupPath).exists())

        installedOf(run(tinyBytes, store))
        assertFalse("the next install clears the rest away", File(root, oldPath).exists())
        assertTrue("and its own model loads", loader.load("tiny") is ModelLoader.LoadResult.Ready)
    }

    @Test
    fun `the part-way removal runs while the new archive is in place`() {
        val root = tmp.newFolder()
        val archiveAtRemoval = ArrayList<ByteArray>()
        val deleted = ArrayList<String>()
        val probe = LocalModelStore(root)
        val store = LocalModelStore(root, remove = partwayRemoval(probe, archiveAtRemoval, deleted))
        installedOf(run(tinyBytes, store))

        installedOf(run(second, store))

        assertEquals("the removal ran exactly once", 1, archiveAtRemoval.size)
        assertArrayEquals(
            "the archive in place during the removal is the NEW one",
            second,
            archiveAtRemoval.single(),
        )
        assertFalse("and it is not the earlier one", archiveAtRemoval.single().contentEquals(tinyBytes))
    }
}
