package dev.breaker.server.syncapi.servicecheck

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Tests for the symlink and bounded-read rules added to ServiceKeyFile.
// These tests need a POSIX file system (Linux or macOS): they set and read permission bits
// and create symbolic links.
internal class ServiceKeyFileLinkTest {

    private lateinit var folder: Path

    @Before
    fun makeFolder() {
        folder = Files.createTempDirectory("service-key-link-test")
    }

    @After
    fun removeFolder() {
        folder.toFile().deleteRecursively()
    }

    private fun keyPath(): Path = folder.resolve("service-key")

    private fun fakeRandom(fill: (Int) -> Byte): SecureRandom = object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            for (index in bytes.indices) {
                bytes[index] = fill(index)
            }
        }
    }

    // Built at run time from the bytes 0 to 31 with the standard encoder and the two character swaps,
    // a different route from the production code, so a secret scan sees no key-shaped literal.
    private val countingFill: (Int) -> Byte = { index -> index.toByte() }
    private val countingKey: String = java.util.Base64.getEncoder()
        .encodeToString(ByteArray(32) { index -> index.toByte() })
        .trimEnd('=').replace('+', '-').replace('/', '_')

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
    fun `a symbolic link is refused and the message names the path`() {
        val target = folder.resolve("real-key")
        writeFile(target, countingKey, "rw-------")
        val link = keyPath()
        Files.createSymbolicLink(link, target)
        val message = refusalText { ServiceKeyFile.loadOrCreate(link, fakeRandom(countingFill)) }
        assertTrue("sync-api: symlink must be refused but was: $message", message.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: symlink must name the path but was: $message", message.contains(link.toString()))
    }

    @Test
    fun `a symbolic link to a file larger than a key is refused as not a regular file and the target is not looked at`() {
        val target = folder.resolve("big-file")
        writeFile(target, countingKey + "\nA", "rw-------")
        val link = keyPath()
        Files.createSymbolicLink(link, target)
        val message = refusalText { ServiceKeyFile.loadOrCreate(link, fakeRandom(countingFill)) }
        assertTrue("sync-api: must be refused as not a regular file but was: $message", message.contains("not a regular file"))
        assertFalse("sync-api: the target must not be judged by its size but was: $message", message.contains("is larger than a key"))
        assertFalse("sync-api: the message must not hold the target text", message.contains(countingKey))
    }

    @Test
    fun `a plain good key file still returns its key and is left as it was`() {
        writeFile(keyPath(), countingKey + "\n", "rw-------")
        assertEquals("sync-api: the key", countingKey, ServiceKeyFile.loadOrCreate(keyPath(), fakeRandom(countingFill)))
        assertEquals("sync-api: the file keeps its bytes", countingKey + "\n", Files.readString(keyPath()))
    }

    @Test
    fun `a directory in place of the key file is refused as not a regular file`() {
        val dir = keyPath()
        Files.createDirectory(dir)
        val message = refusalText { ServiceKeyFile.loadOrCreate(dir, fakeRandom(countingFill)) }
        assertTrue("sync-api: directory must be refused but was: $message", message.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: directory must name the path but was: $message", message.contains(dir.toString()))
    }

    @Test
    fun `a broken symbolic link is refused as not a regular file`() {
        val broken = keyPath()
        Files.createSymbolicLink(broken, folder.resolve("does-not-exist"))
        val message = refusalText { ServiceKeyFile.loadOrCreate(broken, fakeRandom(countingFill)) }
        assertTrue("sync-api: broken symlink must be refused but was: $message", message.contains("does not exist or is not a regular file"))
        assertTrue("sync-api: broken symlink must name the path but was: $message", message.contains(broken.toString()))
        assertFalse("sync-api: the link target must not be created", Files.exists(folder.resolve("does-not-exist")))
        assertEquals("sync-api: nothing but the link is left in the folder", 1, folder.toFile().list()!!.size)
    }
}