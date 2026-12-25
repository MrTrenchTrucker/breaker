package dev.breaker.dictation.stt.ondevice

import java.io.File
import java.io.IOException
import java.nio.file.attribute.BasicFileAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Looks that fail the first [times] times something is at [path] and work otherwise, as after a short storage error. */
internal class FailingLook(private val path: File, private var times: Int) : (File) -> BasicFileAttributes {
    var failed = 0

    override fun invoke(file: File): BasicFileAttributes {
        if (file == path && times > 0 && file.exists()) {
            times--
            failed++
            throw IOException("the look at $file failed")
        }
        return attributesOnDisk(file)
    }
}

/**
 * A look that fails says nothing. Nothing is deleted, moved or written over because of it: a load refuses, an install
 * refuses, and the next one looks again.
 */
class ModelSwapNotKnownTest : ModelSwapFixture() {

    private val oneFile = TarFixtures.TINY_FILES[1]

    private fun blind(root: File, path: String, times: Int): Pair<LocalModelStore, FailingLook> {
        val look = FailingLook(File(root, path), times)
        return LocalModelStore(root, attributesOf = look) to look
    }

    /** Everything below [root] with its size, so that a test can say that nothing changed. */
    private fun everythingIn(root: File): List<String> =
        root.walkTopDown().filter { it.isFile }.map { "${it.relativeTo(root)} ${it.length()}" }.sorted().toList()

    /** The process ended between the two renames: nothing is installed, the first version waits in `tiny.old`. */
    private fun rootBetweenTheRenames(): File {
        val root = rootWithOld()
        val seen = Steps()
        seen.installer(seen.store(rootWithOld()), newBytes).install(update)
        val steps = Steps(at = seen.seen.indexOf("rename tiny.next to tiny") + 1, kill = true)
        untilKilled("second rename") { steps.installer(steps.store(root), newBytes).install(update) }
        assertEquals(listOf("tiny.next", "tiny.old"), stagingOf(root))
        return root
    }

    private fun assertRefusedAndKept(result: ModelLoader.LoadResult, label: String) {
        val refused = stampRefusedOf(result)
        assertEquals(label, ModelLoader.Refusal.ENGINE_UNUSABLE, refused.refusal)
        assertFalse(label, refused.leftOnDisk)
    }

    private fun assertInstallRefused(root: File, store: LocalModelStore, label: String) {
        val before = everythingIn(root)
        val steps = Steps()
        val refused = refusedOf(steps.installer(store, newBytes).install(update))
        assertEquals(label, ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertEquals("$label: nothing is downloaded", emptyList<String>(), steps.seen)
        assertEquals("$label: nothing is touched", before, everythingIn(root))
    }

    @Test
    fun `an unpacked file that cannot be looked at for a moment is not deleted`() {
        val root = rootWithOld()
        val (store, look) = blind(root, "tiny/files/$oneFile", times = 1)
        val before = everythingIn(root)
        assertRefusedAndKept(loaderOn(store).load("tiny"), "one failed look")
        assertEquals("fixture: the look failed", 1, look.failed)
        assertEquals("nothing is touched", before, everythingIn(root))
        assertEquals("the next load works", tinyPin, loadedFrom(root, "next load", store))
    }

    @Test
    fun `the last copy in staging is not cleared away because a look at it failed`() {
        val root = rootBetweenTheRenames()
        assertTrue("fixture: the new copy is cut", File(root, ".staging/tiny.next/files/$oneFile").delete())
        val (store, look) = blind(root, ".staging/tiny.old/model.archive", times = 1)
        assertInstallRefused(root, store, "one failed look")
        assertEquals("fixture: the look failed", 1, look.failed)
        assertEquals("the old version comes home", tinyPin, loadedFrom(root, "next start", store))
        updateOn(store)
        assertEquals("and the next install works", newPin, loadedFrom(root, "next install"))
    }

    @Test
    fun `an installed copy is not taken for an empty folder because a look at it failed`() {
        val root = rootWithOld()
        val keepsOld = LocalModelStore(root, remove = { it.name != "tiny.old" && it.deleteRecursively() })
        updateOn(keepsOld)
        assertEquals("fixture: the earlier version is left over", listOf("tiny.old"), stagingOf(root))
        for (times in 1..4) {
            val (store, look) = blind(root, "tiny/model.archive", times)
            val before = everythingIn(root)
            val result = loaderOn(store).load("tiny")
            if (result is ModelLoader.LoadResult.Refused) assertRefusedAndKept(result, "$times failed looks")
            assertTrue("fixture: a look failed", look.failed > 0)
            assertEquals("$times failed looks: nothing is touched", before, everythingIn(root))
            assertEquals("$times failed looks: the installed version", newPin, loadedFrom(root, "$times failed looks"))
        }
        val (store, _) = blind(root, "tiny/model.archive", times = 2)
        assertInstallRefused(root, store, "two failed looks")
        assertEquals(newPin, loadedFrom(root, "after the refused install", store))
    }

    @Test
    fun `an old copy without its files does not take the place of a whole new one`() {
        val root = rootBetweenTheRenames()
        assertTrue(File(root, ".staging/tiny.old/files").deleteRecursively())
        assertEquals(newPin, loadedFrom(root, "the new copy is whole"))
    }

    @Test
    fun `a finished download is not thrown away because its stamp cannot be looked at`() {
        val root = rootBetweenTheRenames()
        assertTrue("fixture: a first install, no earlier version", File(root, ".staging/tiny.old").deleteRecursively())
        val stamp = File(root, ".staging/tiny.next/files/${UnpackedStamp.FILE_NAME}")
        val text = stamp.readText()
        // A folder in its place cannot be read, and the look at it fails too.
        assertTrue(stamp.delete() && stamp.mkdir())
        val (store, look) = blind(root, stamp.relativeTo(root).path, times = 1)
        assertInstallRefused(root, store, "one failed look")
        assertEquals("fixture: the look failed", 1, look.failed)
        assertTrue(stamp.delete())
        stamp.writeText(text)
        assertEquals(newPin, loadedFrom(root, "next start", store))
    }

    @Test
    fun `a finished copy whose stamp says nothing comes home when there is no better one`() {
        for (left in listOf("", "unpacked-stamp 1\narch")) {
            val root = rootBetweenTheRenames()
            File(root, ".staging/tiny.next/files/${UnpackedStamp.FILE_NAME}").writeText(left)
            assertEquals("'$left': a whole earlier version is better", tinyPin, loadedFrom(root, "earlier version"))

            val alone = rootBetweenTheRenames()
            assertTrue(File(alone, ".staging/tiny.old").deleteRecursively())
            File(alone, ".staging/tiny.next/files/${UnpackedStamp.FILE_NAME}").writeText(left)
            val store = LocalModelStore(alone)
            val result = loaderOn(store).load("tiny")
            assertEquals("'$left': its marker proves it", newPin, stampReadyOf(result).model.digest)
            assertEquals("'$left': and it has a stamp again", newPin, store.installedDigest("tiny"))
        }
    }

    @Test
    fun `a new copy that was not seen to be whole does not take the place of the old one`() {
        val newArchive = ".staging/tiny.next/model.archive"
        val root = rootWithOld()
        val (store, look) = blind(root, newArchive, times = 1)
        val refused = refusedOf(Steps().installer(store, newBytes).install(update))
        assertEquals("fixture: the look failed", 1, look.failed)
        assertEquals("a failed look", ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertEquals("a failed look: the old version is there", tinyPin, loadedFrom(root, "a failed look", store))

        for (left in listOf("", "unpacked-stamp 1\narch")) {
            val other = rootWithOld()
            val stamp = File(other, ".staging/tiny.next/files/${UnpackedStamp.FILE_NAME}")
            // The stamp says nothing any more at the moment the swap looks at the new copy.
            val spoiling: (File) -> BasicFileAttributes = { file ->
                if (file == File(other, newArchive)) stamp.writeText(left)
                attributesOnDisk(file)
            }
            val spoilt = LocalModelStore(other, attributesOf = spoiling)
            val answer = refusedOf(Steps().installer(spoilt, newBytes).install(update))
            assertEquals("stamp '$left'", ModelInstaller.Refusal.MOVE_FAILED, answer.refusal)
            assertEquals("stamp '$left': the old version is there", tinyPin, loadedFrom(other, "stamp '$left'"))
        }
    }

    @Test
    fun `a first install whose new copy could not be looked at keeps it for the next start`() {
        val root = tmp.newFolder()
        // One look by the swap and one by the clearing after it.
        val (store, look) = blind(root, ".staging/tiny.next/model.archive", times = 2)
        val refused = refusedOf(Steps().installer(store, newBytes).install(update))
        assertEquals(ModelInstaller.Refusal.MOVE_FAILED, refused.refusal)
        assertEquals("fixture: both looks failed", 2, look.failed)
        assertEquals("the finished copy is not thrown away", newPin, loadedFrom(root, "next start", store))
    }

    @Test
    fun `a backup that cannot be looked at is not cleared away`() {
        val root = rootWithOld()
        val backup = File(root, ".staging/tiny.backup")
        assertTrue(File(root, "tiny/model.archive").renameTo(backup))
        for (path in listOf(".staging/tiny.backup", "tiny/files")) {
            val (store, look) = blind(root, path, times = 1)
            assertInstallRefused(root, store, path)
            assertEquals("fixture: the look failed", 1, look.failed)
            assertTrue("$path: the archive is still there", backup.isFile)
        }
        assertEquals(tinyPin, loadedFrom(root, "next start"))
    }

    @Test
    fun `the user's delete does not leave a copy behind because a look at it failed`() {
        for (path in listOf(".staging/tiny.old", ".staging/tiny.next", "tiny")) {
            val root = rootBetweenTheRenames()
            assertTrue(File(root, "tiny").mkdirs())
            val (store, look) = blind(root, path, times = 1)
            assertTrue(path, store.delete("tiny"))
            assertEquals("fixture: the look failed", 1, look.failed)
            assertEquals("$path: nothing can come back", emptyList<String>(), stagingOf(root))
            assertFalse(path, store.isInstalled("tiny"))
        }
    }

    @Test
    fun `below a plain file there is nothing, and that is seen`() {
        val file = Fixtures.writeText(File(tmp.newFolder(), "plain"), "x")
        val looks = FileLook()
        assertTrue(looks.at(File(file, "model.archive")) is Look.NotThere)
        assertTrue(looks.at(File(file.parentFile, "absent/deep")) is Look.NotThere)
        assertEquals(true, looks.at(file).isFilled)
        assertEquals("a folder is no archive", false, looks.at(checkNotNull(file.parentFile)).isFilled)
        assertEquals("nothing was said", null, FileLook { throw IOException("no answer") }.at(file).isFilled)
        assertEquals("nothing was said", null, FileLook { throw SecurityException("no answer") }.at(file).isFilled)
    }
}
