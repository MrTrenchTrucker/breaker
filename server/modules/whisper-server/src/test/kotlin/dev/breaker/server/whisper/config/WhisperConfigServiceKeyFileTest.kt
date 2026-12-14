package dev.breaker.server.whisper.config

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE: the service key reaches whisper-server as the file
 * sync-api made, read with sync-api's own rules (size, owner-only mode, 43 URL-safe characters).
 * Exactly one of the key and the key file may be set, and the key text is never in a refusal or
 * in the configuration's string form.
 */
internal class WhisperConfigServiceKeyFileTest {

    private val folder: Path = Files.createTempDirectory("whisper-key-file-test")

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
    )

    @After
    fun removeFolder() {
        folder.toFile().deleteRecursively()
    }

    private fun keyFile(text: String, mode: String = "rw-------", name: String = "service-key"): Path {
        val file = folder.resolve(name)
        Files.write(file, text.toByteArray(Charsets.US_ASCII))
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode))
        return file
    }

    private fun envWithFile(file: Path): Map<String, String> =
        baseEnv + ("BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE" to file.toString())

    private fun refusal(env: Map<String, String>): String {
        try {
            WhisperConfig.fromEnv(env)
        } catch (thrown: IllegalStateException) {
            return thrown.message ?: ""
        }
        throw AssertionError("whisper-server: the configuration was accepted but must be refused")
    }

    @Test
    fun `a well-formed owner-only key file is read into the config`() {
        val config = WhisperConfig.fromEnv(envWithFile(keyFile(KEY)))

        assertEquals("whisper-server: the key in the file must become the service key", KEY, config.syncApiServiceKey)
    }

    @Test
    fun `one trailing newline is allowed and removed`() {
        val config = WhisperConfig.fromEnv(envWithFile(keyFile(KEY + "\n")))

        assertEquals("whisper-server: the trailing newline must not be part of the key", KEY, config.syncApiServiceKey)
    }

    @Test
    fun `a file group or others can read is refused naming the variable`() {
        val message = refusal(envWithFile(keyFile(KEY, mode = "rw-r--r--")))

        assertTrue("whisper-server: a loose mode must name the variable: $message", message.contains(FILE_VAR))
        assertTrue("whisper-server: a loose mode must say the file must be owner-only: $message", message.contains("owner only"))
        assertFalse("whisper-server: a refusal must never carry the key: $message", message.contains(KEY))
    }

    @Test
    fun `a file larger than a key is refused without being read`() {
        val message = refusal(envWithFile(keyFile(KEY + KEY)))

        assertTrue("whisper-server: an oversized file must be refused as larger than a key: $message", message.contains("larger than a key"))
        assertFalse("whisper-server: a refusal must never carry the file text: $message", message.contains(KEY))
    }

    @Test
    fun `a key with a character outside the alphabet is refused`() {
        val message = refusal(envWithFile(keyFile(KEY.dropLast(1) + "+")))

        assertTrue("whisper-server: a bad character must be refused as not well-formed: $message", message.contains("not a well-formed service key"))
        assertTrue("whisper-server: the refusal must name the variable: $message", message.contains(FILE_VAR))
    }

    @Test
    fun `a short key is refused`() {
        val message = refusal(envWithFile(keyFile(KEY.drop(1))))

        assertTrue("whisper-server: a short key must be refused as not well-formed: $message", message.contains("not a well-formed service key"))
    }

    @Test
    fun `a missing file is refused naming the variable`() {
        val message = refusal(envWithFile(folder.resolve("absent")))

        assertTrue("whisper-server: a missing file must name the variable: $message", message.contains(FILE_VAR))
    }

    @Test
    fun `a blank file variable is refused naming the variable`() {
        val message = refusal(baseEnv + (FILE_VAR to "  "))

        assertTrue("whisper-server: a blank path must name the variable: $message", message.contains(FILE_VAR))
    }

    @Test
    fun `both the key and the key file set is refused naming both`() {
        val message = refusal(envWithFile(keyFile(KEY)) + (KEY_VAR to "svc-key-123"))

        assertTrue("whisper-server: the refusal must name the key variable: $message", message.contains(KEY_VAR))
        assertTrue("whisper-server: the refusal must name the key file variable: $message", message.contains(FILE_VAR))
        assertFalse("whisper-server: a refusal must never carry a key: $message", message.contains("svc-key-123"))
    }

    @Test
    fun `neither the key nor the key file set is refused naming both`() {
        val message = refusal(baseEnv)

        assertTrue("whisper-server: the refusal must name the key variable: $message", message.contains(KEY_VAR))
        assertTrue("whisper-server: the refusal must name the key file variable: $message", message.contains(FILE_VAR))
    }

    @Test
    fun `the string form of the configuration never carries the key`() {
        val fromFile = WhisperConfig.fromEnv(envWithFile(keyFile(KEY)))
        val fromEnv = WhisperConfig.fromEnv(baseEnv + (KEY_VAR to "svc-key-123"))

        assertFalse("whisper-server: toString must not print a key read from the file: $fromFile", fromFile.toString().contains(KEY))
        assertFalse("whisper-server: toString must not print a key from the env: $fromEnv", fromEnv.toString().contains("svc-key-123"))
        assertTrue("whisper-server: toString must still say a key is set: $fromEnv", fromEnv.toString().contains("<redacted>"))
    }

    @Test
    fun `a symbolic link to a good key file is refused naming the variable`() {
        val realFile = keyFile(KEY)
        val linkFile = folder.resolve("service-key-link")
        Files.createSymbolicLink(linkFile, realFile)
        val message = refusal(envWithFile(linkFile))

        assertTrue("whisper-server: a symlink must name the variable: $message", message.contains(FILE_VAR))
        assertTrue("whisper-server: a symlink must be refused as not a regular file: $message", message.contains("not a regular file"))
        assertFalse("whisper-server: a refusal must never carry the key: $message", message.contains(KEY))
    }

    private companion object {
        const val KEY_VAR = "BREAKER_WHISPER_SYNC_API_SERVICE_KEY"
        const val FILE_VAR = "BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE"

        /** 43 characters of the URL-safe alphabet, the shape sync-api writes. */
        // A repeated character, not a random-looking literal: a secret scan reads one as a key.
        val KEY: String = "_".repeat(43)
    }
}
