package dev.breaker.server.syncapi.accounts

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Tests for the symlink and bounded-read rules added to InstallCode.
// These tests need a POSIX file system (Linux or macOS): they set and read permission bits
// and create symbolic links.
internal class InstallCodeLinkTest {

    private lateinit var folder: Path

    @Before
    fun makeFolder() {
        folder = Files.createTempDirectory("install-code-link-test")
    }

    @After
    fun removeFolder() {
        folder.toFile().deleteRecursively()
    }

    private fun codePath(): Path = folder.resolve("install-code")

    private fun fakeRandom(fill: (Int) -> Byte): SecureRandom = object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            for (index in bytes.indices) {
                bytes[index] = fill(index)
            }
        }
    }

    // Built at run time from the bytes 0 to 31 with the standard encoder and the two character swaps,
    // a different route from the production code, so a secret scan sees no code-shaped literal.
    private val countingFill: (Int) -> Byte = { index -> index.toByte() }
    private val countingCode: String = java.util.Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(ByteArray(32) { index -> index.toByte() })

    private fun writeFile(path: Path, text: String, mode: String) {
        Files.writeString(path, text)
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))
    }

    private fun refusalText(block: () -> Unit): String {
        val outcome = runCatching(block)
        assertTrue("sync-api: the call was expected to be refused but it returned", outcome.isFailure)
        val failure = outcome.exceptionOrNull()
        assertTrue("sync-api: expected IllegalStateException but got $failure", failure is IllegalStateException)
        return failure?.message ?: ""
    }

    @Test
    fun `a symbolic link to a good owner only code file is refused by loadOrCreate and read`() {
        val target = folder.resolve("real-code")
        writeFile(target, countingCode + "\n", "rw-------")
        val link = codePath()
        Files.createSymbolicLink(link, target)

        val msgCreate = refusalText { InstallCode.loadOrCreate(link, fakeRandom(countingFill)) }
        assertTrue("sync-api: loadOrCreate symlink must be refused but was: $msgCreate", msgCreate.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: loadOrCreate symlink must name the path but was: $msgCreate", msgCreate.contains(link.toString()))
        assertFalse("sync-api: loadOrCreate must not hold the code text", msgCreate.contains(countingCode))

        val msgRead = refusalText { InstallCode.read(link) }
        assertTrue("sync-api: read symlink must be refused but was: $msgRead", msgRead.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: read symlink must name the path but was: $msgRead", msgRead.contains(link.toString()))
        assertFalse("sync-api: read must not hold the code text", msgRead.contains(countingCode))
    }

    @Test
    fun `a dangling symbolic link is refused by read and loadOrCreate and target does not exist`() {
        val broken = codePath()
        Files.createSymbolicLink(broken, folder.resolve("does-not-exist"))

        val msgRead = refusalText { InstallCode.read(broken) }
        assertTrue("sync-api: read dangling symlink must be refused but was: $msgRead", msgRead.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: read dangling symlink must name the path but was: $msgRead", msgRead.contains(broken.toString()))

        val msgCreate = refusalText { InstallCode.loadOrCreate(broken, fakeRandom(countingFill)) }
        assertTrue("sync-api: loadOrCreate dangling symlink must be refused but was: $msgCreate", msgCreate.contains("does not exist or is not a regular file"))

        assertFalse("sync-api: the link target must not be created", Files.exists(folder.resolve("does-not-exist")))
        assertEquals("sync-api: nothing but the link is left in the folder", 1, folder.toFile().list()!!.size)
    }

    @Test
    fun `a symbolic link to a file larger than a code is refused as not a regular file and the target is not looked at`() {
        val target = folder.resolve("big-file")
        writeFile(target, countingCode + "\nA", "rw-------")
        val link = codePath()
        Files.createSymbolicLink(link, target)

        val msgCreate = refusalText { InstallCode.loadOrCreate(link, fakeRandom(countingFill)) }
        assertTrue("sync-api: must be refused as not a regular file but was: $msgCreate", msgCreate.contains("not a regular file"))
        assertFalse("sync-api: the target must not be judged by its size but was: $msgCreate", msgCreate.contains("is larger than an install code"))
        assertFalse("sync-api: the message must not hold the target text", msgCreate.contains(countingCode))

        val msgRead = refusalText { InstallCode.read(link) }
        assertTrue("sync-api: read must be refused as not a regular file but was: $msgRead", msgRead.contains("not a regular file"))
        assertFalse("sync-api: read must not contain the size message but was: $msgRead", msgRead.contains("is larger than an install code"))
    }

    @Test
    fun `a directory in place of the code file is refused as not a regular file`() {
        val dir = codePath()
        Files.createDirectory(dir)

        val msgCreate = refusalText { InstallCode.loadOrCreate(dir, fakeRandom(countingFill)) }
        assertTrue("sync-api: loadOrCreate directory must be refused but was: $msgCreate", msgCreate.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: loadOrCreate directory must name the path but was: $msgCreate", msgCreate.contains(dir.toString()))

        val msgRead = refusalText { InstallCode.read(dir) }
        assertTrue("sync-api: read directory must be refused but was: $msgRead", msgRead.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: read directory must name the path but was: $msgRead", msgRead.contains(dir.toString()))
    }

    @Test
    fun `a plain good code file still returns its code from read and loadOrCreate`() {
        writeFile(codePath(), countingCode + "\n", "rw-------")
        assertEquals("sync-api: read returns the code", countingCode, InstallCode.read(codePath()))
        assertEquals("sync-api: loadOrCreate returns the same code", countingCode, InstallCode.loadOrCreate(codePath(), fakeRandom(countingFill)))
        assertEquals("sync-api: the file keeps its bytes", countingCode + "\n", Files.readString(codePath()))
    }

    @Test
    fun `read of a missing file is still null`() {
        assertNull("sync-api: no file", InstallCode.read(codePath()))
    }
}