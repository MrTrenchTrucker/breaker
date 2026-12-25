package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A re-install whose removal of the earlier model is refused outright. The removal is the last step, after the new
 * model has taken its place, so its failure costs room on the phone and nothing else: the install is a success, the
 * new model is whole, and the next install clears the earlier one away. A removal that deletes one file and then
 * fails is a different case, pinned by ModelInstallerPartwayRemovalTest.
 */
class ModelInstallerRemoveRollbackTest : ModelInstallerUnpackFixture() {

    private val second = TarFixtures.tinyArchive { name -> TarFixtures.contentOf("v2-$name", 48) }

    private val stagedPath = ".staging/model.archive"

    private val backupPath = ".staging/tiny" + LocalModelStore.BACKUP_SUFFIX

    private val oldPath = ".staging/tiny.old"

    @Test
    fun `a failed removal after the swap keeps the new model and discards nothing`() {
        val root = tmp.newFolder()
        val discarded = ArrayList<File>()
        val store = LocalModelStore(
            root,
            remove = { false },
            discard = { file ->
                discarded.add(file)
                file.delete()
            },
        )
        installedOf(run(tinyBytes, store))
        assertTrue("fixture: the earlier install unpacked", store.isExtracted("tiny"))
        assertTrue("fixture: nothing was discarded by the first install", discarded.isEmpty())

        val sink = ArrayList<String>()
        val installed = installedOf(run(second, store, sink = sink))

        assertEquals("the digest is the new one", Fixtures.independentSha256(second), installed.digest)
        assertEquals("no debug line, because nothing went wrong for the user", emptyList<String>(), sink)
        assertTrue("the new archive is in place", store.archiveFile("tiny").isFile)
        assertArrayEquals(
            "the new archive is byte for byte the downloaded one",
            second,
            store.archiveFile("tiny").readBytes(),
        )
        assertFilesHold(store, TarFixtures.TINY_FILES, withStamp = true) { TarFixtures.contentOf("v2-$it", 48) }
        assertEquals("nothing was discarded", emptyList<File>(), discarded)
        assertArrayEquals(
            "the earlier model waits in staging",
            tinyBytes,
            File(root, "$oldPath/model.archive").readBytes(),
        )
        assertFalse("the staged path is empty", File(root, stagedPath).exists())
        assertFalse("no backup is left behind", File(root, backupPath).exists())
    }

    @Test
    fun `an earlier model that cannot be removed blocks the next install and the installed model still stands`() {
        val root = tmp.newFolder()
        val store = LocalModelStore(root, remove = { false }, discard = { false })
        installedOf(run(tinyBytes, store))
        installedOf(run(second, store))
        val archiveBefore = store.archiveFile("tiny").readBytes()
        assertTrue("fixture: the earlier model is still in staging", File(root, oldPath).isDirectory)

        val refused = refusedOf(run(tinyBytes, store))

        assertEquals("there is no free name to move the installed one to", ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertTrue("the new copy could not be deleted", refused.leftOnDisk)
        assertEquals(ModelMessages.SAVE_FAILED + ModelMessages.COULD_NOT_DELETE, refused.detail)
        assertTrue("the installed archive is still in place", store.archiveFile("tiny").isFile)
        assertArrayEquals(
            "the installed archive is byte for byte unchanged",
            archiveBefore,
            store.archiveFile("tiny").readBytes(),
        )
        assertFilesHold(store, TarFixtures.TINY_FILES, withStamp = true) { TarFixtures.contentOf("v2-$it", 48) }
        assertFalse("no backup is left behind", File(root, backupPath).exists())

        installedOf(run(tinyBytes, LocalModelStore(root)))
        assertFalse("a phone that can delete again is clean after one install", File(root, oldPath).exists())
    }
}
