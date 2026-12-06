package dev.breaker.server.training.trainer

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Drives ProcessTrainer with small shell scripts standing in for the Python trainer. */
class ProcessTrainerTest {
    private val dir: File = Files.createTempDirectory("trainer-test").toFile()
    private val input = File(dir, "input").also { it.mkdirs() }
    private val output = File(dir, "out.tar.bz2")

    @Before
    fun needsShell() = assumeTrue("needs /bin/sh", File("/bin/sh").canExecute())

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    private fun script(body: String): String {
        val f = File(dir, "trainer.sh")
        f.writeText("#!/bin/sh\n$body\n")
        f.setExecutable(true)
        return f.absolutePath
    }

    @Test
    fun exit_zero_with_an_output_file_is_an_archive_and_gets_both_paths() = runBlocking {
        val cmd = script("test -d \"$1\" || exit 3\nprintf model > \"$2\"")
        assertEquals(TrainerOutcome.WROTE_ARCHIVE, ProcessTrainer(cmd, 60).train(input, output))
        assertEquals("model", output.readText())
    }

    @Test
    fun a_non_zero_exit_or_no_output_is_a_failure() = runBlocking {
        assertEquals(TrainerOutcome.FAILED, ProcessTrainer(script("printf x > \"$2\"; exit 1"), 60).train(input, output))
        output.delete()
        assertEquals(TrainerOutcome.FAILED, ProcessTrainer(script("exit 0"), 60).train(input, output))
    }

    @Test
    fun a_command_that_cannot_start_is_a_failure() = runBlocking {
        assertEquals(TrainerOutcome.FAILED, ProcessTrainer(File(dir, "missing").absolutePath, 60).train(input, output))
    }

    @Test
    fun the_trainer_sees_only_its_own_settings_never_the_service_key() = runBlocking {
        val parent = mapOf(
            "PATH" to "/usr/bin:/bin",
            "HOME" to dir.absolutePath,
            "BREAKER_TRAINER_BASE_DIR" to "/opt/base",
            "BREAKER_TRAINER_PYTHON" to "/opt/venv/bin/python",
            "BREAKER_TRAINING_SYNC_API_SERVICE_KEY" to "the-service-key",
            "BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE" to "/run/key",
            "BREAKER_TRAINING_DB" to "/data/training.db",
            "AWS_SECRET_ACCESS_KEY" to "other-secret",
        )
        val cmd = script("env > \"$2\"")
        assertEquals(TrainerOutcome.WROTE_ARCHIVE, ProcessTrainer(cmd, 60, parent).train(input, output))
        val seen = output.readLines().map { it.substringBefore('=') }.filter { it.isNotEmpty() && it != "PWD" && it != "SHLVL" && it != "_" }.toSet()
        assertEquals(setOf("PATH", "HOME", "BREAKER_TRAINER_BASE_DIR", "BREAKER_TRAINER_PYTHON"), seen)
        assertFalse(output.readText().contains("the-service-key"))
    }

    @Test
    fun a_trainer_past_its_timeout_is_killed_and_fails() = runBlocking {
        // The script never ends by itself; the 5 s timeout is the input of the test, not a measured speed.
        val pidFile = File(dir, "pid")
        val cmd = script("echo $$ > \"${pidFile.absolutePath}\"\nwhile true; do sleep 1; done")
        assertEquals(TrainerOutcome.FAILED, ProcessTrainer(cmd, 5).train(input, output))
        val pid = pidFile.readText().trim().toLong()
        assertFalse("the trainer process must be gone", ProcessHandle.of(pid).map { it.isAlive }.orElse(false))
    }
}
