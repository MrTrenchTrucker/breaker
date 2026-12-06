package dev.breaker.server.training.config

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE: sync-api's key file, read once at start with sync-api's rules. */
class TrainingConfigKeyFileTest {
    private val dir: File = Files.createTempDirectory("training-key").toFile()
    private val key = "A".repeat(20) + "b-_9".repeat(5) + "xyz"

    private val base = mapOf(
        TrainingConfig.ENV_PORT to "8095",
        TrainingConfig.ENV_DB to "/data/training.db",
        TrainingConfig.ENV_WORK_DIR to "/data/work",
        TrainingConfig.ENV_SYNC_API_URL to "http://10.0.0.2:9001/",
    )

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    private fun keyFile(text: String, mode: String = "rw-------"): String {
        val f = File(dir, "key-${text.length}-$mode")
        f.writeText(text)
        Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString(mode))
        return f.absolutePath
    }

    private fun refusal(env: Map<String, String>): String {
        try {
            TrainingConfig.fromEnv(env)
        } catch (e: IllegalStateException) {
            val text = e.toString()
            assertFalse("a refusal must never carry the key", text.contains(key))
            return text
        }
        fail("expected a refusal")
        error("unreachable")
    }

    @Test
    fun a_good_owner_only_file_gives_the_key_with_or_without_a_trailing_newline() {
        assertEquals(key, TrainingConfig.fromEnv(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key))).syncApiServiceKey)
        assertEquals(key, TrainingConfig.fromEnv(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key + "\n"))).syncApiServiceKey)
    }

    @Test
    fun the_key_and_the_key_file_together_or_neither_are_refused() {
        val both = refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY to "k") + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key)))
        assertTrue(both, both.contains(TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE) && both.contains("both"))
        val neither = refusal(base)
        assertTrue(neither, neither.contains(TrainingConfig.ENV_SYNC_API_SERVICE_KEY))
        assertTrue(refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to " ")).contains("blank"))
    }

    @Test
    fun a_file_readable_by_group_or_others_is_refused() {
        for (mode in listOf("rw-r-----", "rw----r--", "rw-rw----")) {
            val r = refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key, mode)))
            assertTrue("$mode: $r", r.contains("owner only"))
        }
    }

    @Test
    fun a_file_that_is_not_a_43_character_url_safe_key_is_refused() {
        val short = refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key.dropLast(1))))
        assertTrue(short, short.contains("well-formed"))
        val badChar = refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key.dropLast(1) + "+")))
        assertTrue(badChar, badChar.contains("well-formed"))
        val long = refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to keyFile(key + "\n\n")))
        assertTrue("a file larger than a key is not read: $long", long.contains("larger than a key"))
        val missing = refusal(base + (TrainingConfig.ENV_SYNC_API_SERVICE_KEY_FILE to File(dir, "none").absolutePath))
        assertTrue(missing, missing.contains("does not exist"))
    }
}
