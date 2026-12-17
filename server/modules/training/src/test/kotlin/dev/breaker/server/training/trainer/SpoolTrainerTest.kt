package dev.breaker.server.training.trainer

import dev.breaker.server.training.Fixtures
import dev.breaker.shared.api.training.TrainingContract
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The runner's side of the spool, played with plain file writes on one thread. It heartbeats, answers
 * each visible job once with [answer], and acknowledges a cancel with a cancelled status. It records
 * any visible job folder that has no job.json, because a folder must appear whole, by rename.
 */
private class FakeRunner(
    private val spoolIn: File,
    private val spoolOut: File,
    /** Acknowledge a cancel once this many cancel-file creations have been seen; null never acknowledges. */
    private val ackAt: Int? = 1,
    /** False: the runner writes no heartbeat, so the service sees it as silent. */
    private val heartbeat: Boolean = true,
    /** How long the runner parks between its ticks; 10 ms unless a test watches more tightly. */
    private val pollNanos: Long = 10_000_000L,
    private val answer: (jobIn: File, jobOut: File) -> Unit,
) {
    val violations = CopyOnWriteArrayList<String>()

    /** The distinct modification stamps of the cancel file, one per creation the runner has seen. */
    val cancelStamps = CopyOnWriteArrayList<Long>()

    @Volatile
    var sawCancel = false

    /** Jobs the runner has handed to its answer step. A cancel sent before this is above zero skips that step. */
    @Volatile
    var jobsAnswered = 0

    @Volatile
    private var running = true

    private val answered = HashSet<String>()
    private val thread = Thread { loop() }

    fun start() {
        spoolOut.mkdirs()
        thread.start()
    }

    fun stop() {
        running = false
        thread.join(5_000)
    }

    private fun loop() {
        while (running) {
            try {
                tick()
            } catch (e: Exception) {
                violations.add("runner error: ${e.javaClass.simpleName}")
            }
            LockSupport.parkNanos(pollNanos)
        }
    }

    private fun tick() {
        if (heartbeat) File(spoolOut, ".alive").writeText("")
        for (folder in spoolIn.listFiles().orEmpty()) {
            if (folder.name.startsWith(".") || !folder.isDirectory) continue
            if (!File(folder, "job.json").isFile) {
                violations.add("visible without job.json: ${folder.name}")
                continue
            }
            val out = File(spoolOut, folder.name)
            val cancel = File(folder, "cancel")
            if (cancel.exists()) {
                sawCancel = true
                val stamp = cancel.lastModified()
                if (cancelStamps.lastOrNull() != stamp) cancelStamps.add(stamp)
                val need = ackAt
                val acknowledge = need != null && cancelStamps.size >= need
                // Status first, the acknowledgement last: the service deletes the folders only after it sees the ack.
                if (acknowledge && answered.add("cancel:${folder.name}")) {
                    out.mkdirs()
                    writeAtomic(File(out, "status"), """{"state":"cancelled","exit":-1}""")
                    writeAtomic(File(out, "cancel_ack"), "")
                }
            } else if (answered.add(folder.name)) {
                out.mkdirs()
                answer(folder, out)
                jobsAnswered++
            }
        }
    }
}

private fun writeAtomic(target: File, text: String) {
    val tmp = File(target.parentFile, target.name + ".tmp")
    tmp.writeText(text)
    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
}

/**
 * Each forbidden token with the name a hit is reported under. The process and serialisation tokens
 * are literal. The dynamic-code tokens match whole tokens only: a word boundary before them, so that
 * a name which merely ends in one (retrieval( contains eval() is not a hit.
 */
private val FORBIDDEN_TOKENS: List<Pair<String, Regex>> = listOf(
    "ProcessBuilder" to Regex(Regex.escape("ProcessBuilder")),
    "Runtime.getRuntime().exec" to Regex("""Runtime\s*\.\s*getRuntime\s*\(\s*\)\s*\.\s*exec\b"""),
    "pickle" to Regex(Regex.escape("pickle")),
    "torch" to Regex(Regex.escape("torch")),
    "docker.sock" to Regex(Regex.escape("docker.sock")),
    "__import__" to Regex("""\b__import__\b"""),
    "importlib" to Regex("""\bimportlib\b"""),
    "eval(" to Regex("""\beval\s*\("""),
    "exec(" to Regex("""\bexec\s*\("""),
)

private fun stripComments(text: String): String =
    text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("//[^\n]*"), "")

private fun forbiddenTokensIn(text: String): List<String> {
    val code = stripComments(text)
    return FORBIDDEN_TOKENS.filter { (_, pattern) -> pattern.containsMatchIn(code) }.map { (name, _) -> name }
}

class SpoolTrainerTest {
    private val root: File = Files.createTempDirectory("spool-test").toFile()
    private val spoolIn = File(root, "in").apply { mkdirs() }
    private val spoolOut = File(root, "out").apply { mkdirs() }
    private val input = File(root, "input")
    private val output = File(root, "model.tar.bz2")

    init {
        File(input, "wake").mkdirs()
        File(input, "send").mkdirs()
        File(input, "wake/a.wav").writeText("wake-clip")
        File(input, "send/b.wav").writeText("send-clip")
    }

    @After
    fun clean() {
        root.deleteRecursively()
    }

    private fun runSpool(timeoutSeconds: Long = 30, graceSeconds: Long = 0, answer: (File, File) -> Unit): TrainerOutcome {
        val runner = FakeRunner(spoolIn, spoolOut, answer = answer)
        runner.start()
        val outcome = try {
            runBlocking { SpoolTrainer(spoolIn, spoolOut, timeoutSeconds, graceSeconds, 20).train(input, output) }
        } finally {
            runner.stop()
        }
        assertEquals("every visible job folder must carry job.json", emptyList<String>(), runner.violations.toList())
        return outcome
    }

    @Test
    fun a_done_run_copies_the_archive_and_leaves_no_job_folder() {
        val outcome = runSpool {_, out ->
            writeAtomic(File(out, "model.tar.bz2"), "archive-bytes")
            writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
        }
        assertEquals(TrainerOutcome.WROTE_ARCHIVE, outcome)
        assertEquals("archive-bytes", output.readText())
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals(emptyList<String>(), spoolOut.listFiles { f -> f.isDirectory }.orEmpty().map { it.name })
    }

    @Test
    fun the_job_folder_appears_whole_with_its_input_and_job_json() {
        val seen = CopyOnWriteArrayList<String>()
        runSpool {jobIn, out ->
            seen.add(File(jobIn, "job.json").readText())
            seen.add(File(jobIn, "input/wake/a.wav").readText() + "|" + File(jobIn, "input/send/b.wav").readText())
            writeAtomic(File(out, "status"), """{"state":"failed","exit":1}""")
        }
        assertEquals(listOf("""{"version":1,"timeout_s":30}""", "wake-clip|send-clip"), seen.toList())
    }

    @Test
    fun failed_timeout_and_cancelled_states_are_failures() {
        for (state in listOf("failed", "timeout", "cancelled")) {
            val outcome = runSpool {_, out -> writeAtomic(File(out, "status"), """{"state":"$state","exit":1}""") }
            assertEquals(state, TrainerOutcome.FAILED, outcome)
        }
        assertFalse(output.exists())
    }

    @Test
    fun a_status_with_an_extra_key_is_a_failure() {
        val outcome = runSpool {_, out -> writeAtomic(File(out, "status"), """{"state":"done","exit":0,"extra":1}""") }
        assertEquals(TrainerOutcome.FAILED, outcome)
    }

    @Test
    fun a_status_over_4096_bytes_is_a_failure() {
        val padded = """{"state":"done","exit":0,"pad":"${"x".repeat(4096)}"}"""
        assertEquals(TrainerOutcome.FAILED, runSpool {_, out -> writeAtomic(File(out, "status"), padded) })
    }

    @Test
    fun a_status_whose_state_is_not_a_string_is_a_failure() {
        assertEquals(TrainerOutcome.FAILED, runSpool {_, out -> writeAtomic(File(out, "status"), """{"state":0,"exit":0}""") })
    }

    /**
     * The link's target, outside the job's output folder, is a valid done status with exit 0, and a real
     * archive sits in place at model.tar.bz2. A followed link would answer done, so the archive would be
     * copied out and the run would succeed; the link must not be followed, so the run must fail.
     */
    @Test
    fun a_symlinked_status_is_a_failure_even_when_its_target_is_a_valid_done_status() {
        val target = File(root, "outside-status.json").apply { writeText("""{"state":"done","exit":0}""") }
        val outcome = runSpool { _, out ->
            File(out, "model.tar.bz2").writeBytes(Fixtures.archive())
            Files.createSymbolicLink(File(out, "status").toPath(), target.toPath())
        }
        assertEquals(TrainerOutcome.FAILED, outcome)
        assertFalse("the archive must not be copied out through a followed status link", output.exists())
    }

    /**
     * The link's target, outside the job's output folder, is a valid archive, and the status is a valid
     * done with exit 0. A followed link would copy a good archive out, so the run would succeed; the link
     * must not be followed, so the run must fail.
     */
    @Test
    fun a_symlinked_archive_is_a_failure_even_when_its_target_is_a_valid_archive() {
        val target = File(root, "outside-model.tar.bz2").apply { writeBytes(Fixtures.archive()) }
        val outcome = runSpool { _, out ->
            Files.createSymbolicLink(File(out, "model.tar.bz2").toPath(), target.toPath())
            writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
        }
        assertEquals(TrainerOutcome.FAILED, outcome)
        assertFalse("the archive must not be copied out through a followed archive link", output.exists())
    }

    @Test
    fun an_archive_over_the_cap_is_a_failure() {
        val outcome = runSpool {_, out ->
            RandomAccessFile(File(out, "model.tar.bz2"), "rw").use { it.setLength(TrainingContract.MAX_MODEL_BYTES.toLong() + 1L) }
            writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
        }
        assertEquals(TrainerOutcome.FAILED, outcome)
        assertFalse(output.exists())
    }

    @Test
    fun no_status_past_the_timeout_and_grace_is_runner_unresponsive() {
        assertEquals(TrainerOutcome.RUNNER_UNRESPONSIVE, runSpool(timeoutSeconds = 1, graceSeconds = 0) { _, _ -> })
        assertFalse(output.exists())
    }

    @Test
    fun cancelling_the_caller_writes_the_cancel_file_and_removes_the_job_folders() {
        val runner = FakeRunner(spoolIn, spoolOut) { _, _ -> }
        runner.start()
        try {
            runBlocking {
                val call = launch(Dispatchers.Default) {
                    SpoolTrainer(spoolIn, spoolOut, 30, 0, 20).train(input, output)
                }
                withTimeout(10_000) {
                    while (spoolIn.listFiles().orEmpty().none { !it.name.startsWith(".") }) {
                        delay(10)
                    }
                }
                call.cancelAndJoin()
            }
        } finally {
            runner.stop()
        }
        assertTrue("the runner must have seen the cancel file", runner.sawCancel)
        assertFalse(output.exists())
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals(emptyList<String>(), spoolOut.listFiles { f -> f.isDirectory }.orEmpty().map { it.name })
        assertEquals(emptyList<String>(), runner.violations.toList())
    }

    @Test
    fun no_process_start_or_kill_code_in_the_training_sources_parsed_lines_comments_stripped() {
        val main = File("src/main/kotlin/dev/breaker/server/training")
        assertTrue("the source folder must exist", main.isDirectory)
        val hits = main.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") }
            .flatMap { file -> forbiddenTokensIn(file.readText()).map { "${file.name}: $it" } }
            .toList()
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun the_source_scan_finds_a_planted_token_and_ignores_a_commented_one() {
        val planted = "val p = ProcessBuilder(\"x\") // torch\n/* docker.sock */"
        assertEquals(listOf("ProcessBuilder"), forbiddenTokensIn(planted))
        val dynamic = listOf(
            "__import__" to "val m = __import__(\"os\")",
            "importlib" to "import importlib.util",
            "eval(" to "val r = eval(\"1 + 1\")",
            "exec(" to "exec(\"x = 1\")",
        )
        for ((name, code) in dynamic) {
            assertEquals("planted in code: $name", listOf(name), forbiddenTokensIn(code))
            assertEquals("only in a comment: $name", emptyList<String>(), forbiddenTokensIn("// $code\n/* $code */"))
        }
    }

    @Test
    fun retrieval_call_is_not_a_hit_the_word_boundary_control() {
        assertEquals(emptyList<String>(), forbiddenTokensIn("val hits = retrieval(query)\nval again = retrieval (query)"))
    }

    /** Starts a run, cancels its caller once the job is visible, and returns the cancellation the run threw, or null. */
    private fun cancelledRun(runner: FakeRunner, trainer: SpoolTrainer): CancellationException? {
        runner.start()
        try {
            return runBlocking {
                val call = async(Dispatchers.Default) { trainer.train(input, output) }
                withTimeout(10_000) {
                    while (spoolIn.listFiles().orEmpty().none { !it.name.startsWith(".") }) {
                        delay(10)
                    }
                    // The runner must take the job first: a cancel file that is already there when it first
                    // sees the job skips its answer step, so a test that depends on that step would wait out
                    // both ack waits (10 s) about one run in three.
                    while (runner.jobsAnswered == 0) {
                        delay(10)
                    }
                }
                call.cancel()
                try {
                    call.await()
                    null
                } catch (e: CancellationException) {
                    e
                }
            }
        } finally {
            runner.stop()
        }
    }

    @Test
    fun a_runner_that_never_acks_the_cancel_is_flagged_after_one_re_ask_and_the_cancellation_is_rethrown() {
        val runner = FakeRunner(spoolIn, spoolOut, ackAt = null) { _, _ -> }
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, ackWaitNanos = 200_000_000L)
        assertTrue("the cancellation must be rethrown, not turned into an outcome", cancelledRun(runner, trainer) != null)
        assertEquals("the cancel file must be created twice: the first try and the re-ask", 2, runner.cancelStamps.size)
        assertTrue("the missed ack must be observable", trainer.unresponsiveAfterCancel)
        assertFalse(output.exists())
    }

    @Test
    fun a_runner_that_acks_the_first_cancel_is_not_flagged() {
        val runner = FakeRunner(spoolIn, spoolOut, ackAt = 1) { _, _ -> }
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, ackWaitNanos = 200_000_000L)
        assertTrue("the cancellation must be rethrown", cancelledRun(runner, trainer) != null)
        assertEquals("one creation only: the ack came on the first try", 1, runner.cancelStamps.size)
        assertFalse(trainer.unresponsiveAfterCancel)
    }

    @Test
    fun a_runner_that_acks_only_after_the_re_ask_is_not_flagged() {
        val runner = FakeRunner(spoolIn, spoolOut, ackAt = 2) { _, _ -> }
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, ackWaitNanos = 200_000_000L)
        assertTrue("the cancellation must be rethrown", cancelledRun(runner, trainer) != null)
        assertEquals("two creations: the first try and the re-ask", 2, runner.cancelStamps.size)
        assertFalse("the ack came on the re-ask, so the runner is not flagged", trainer.unresponsiveAfterCancel)
    }

    @Test
    fun a_process_started_through_the_runtime_is_a_hit() {
        assertTrue(forbiddenTokensIn("val p = Runtime.getRuntime().exec(\"x\")").contains("Runtime.getRuntime().exec"))
        assertTrue(forbiddenTokensIn("val p = Runtime . getRuntime ( ) . exec ( \"x\" )").contains("Runtime.getRuntime().exec"))
    }

    @Test
    fun the_shutdown_hook_through_the_runtime_is_not_a_hit_the_narrowing_control() {
        assertEquals(emptyList<String>(), forbiddenTokensIn("Runtime.getRuntime().addShutdownHook(Thread { })"))
    }

    /**
     * The one legitimate occurrence of the runtime in the training main sources: TrainingApi.kt line 33
     * registers the JVM shutdown hook, which starts no process. It is named here so the card can see it.
     * The scan does not exempt the file; the narrowed token simply does not match the hook.
     */
    @Test
    fun the_legitimate_shutdown_hook_in_training_api_is_named_and_unflagged() {
        val line = File("src/main/kotlin/dev/breaker/server/training/http/TrainingApi.kt").readLines()[32]
        assertTrue("line 33 must be the shutdown hook: $line", line.contains("Runtime.getRuntime().addShutdownHook(Thread {"))
        assertEquals(emptyList<String>(), forbiddenTokensIn(line))
    }

    /** Runs one job with a time limit of [timeoutSeconds] and no grace, and returns the outcome with its trainer. */
    private fun timedRun(runner: FakeRunner, timeoutSeconds: Long): Pair<TrainerOutcome, SpoolTrainer> {
        runner.start()
        val trainer = SpoolTrainer(spoolIn, spoolOut, timeoutSeconds, 0, 20, ackWaitNanos = 200_000_000L)
        val outcome = try {
            runBlocking { trainer.train(input, output) }
        } finally {
            runner.stop()
        }
        assertEquals("every visible job folder must carry job.json", emptyList<String>(), runner.violations.toList())
        return outcome to trainer
    }

    /** A runner that keeps heartbeating and never acknowledges: at the limit the service must ask it to cancel. */
    @Test
    fun a_heartbeating_runner_past_the_limit_is_asked_to_cancel_and_flagged_when_it_never_acks() {
        val runner = FakeRunner(spoolIn, spoolOut, ackAt = null) { _, _ -> }
        val (outcome, trainer) = timedRun(runner, timeoutSeconds = 1)
        assertEquals(TrainerOutcome.RUNNER_UNRESPONSIVE, outcome)
        assertTrue("the runner must have seen a cancel file at the limit", runner.sawCancel)
        assertTrue("the missed ack must be observable", trainer.unresponsiveAfterCancel)
        assertFalse(output.exists())
    }

    /** The same limit, but the runner acknowledges the cancel: the run is not flagged. */
    @Test
    fun a_heartbeating_runner_that_acks_the_limit_cancel_is_not_flagged() {
        val runner = FakeRunner(spoolIn, spoolOut) { _, _ -> }
        val (outcome, trainer) = timedRun(runner, timeoutSeconds = 1)
        assertEquals(TrainerOutcome.RUNNER_UNRESPONSIVE, outcome)
        assertTrue("the runner must have seen a cancel file at the limit", runner.sawCancel)
        assertFalse("the ack came, so the runner is not flagged", trainer.unresponsiveAfterCancel)
        assertFalse(output.exists())
    }

    /**
     * Control: a silent runner gets no cancel file. The silence limit is 30 s of real time, so this test
     * waits about 30 s; the silent exit it reaches is the existing one, which must still write nothing.
     */
    @Test
    fun a_silent_runner_gets_no_cancel_file() {
        val runner = FakeRunner(spoolIn, spoolOut, heartbeat = false) { _, _ -> }
        val (outcome, trainer) = timedRun(runner, timeoutSeconds = 31)
        assertEquals(TrainerOutcome.RUNNER_UNRESPONSIVE, outcome)
        assertFalse("a silent runner must get no cancel file", runner.sawCancel)
        assertTrue(runner.cancelStamps.isEmpty())
        assertFalse(trainer.unresponsiveAfterCancel)
    }

    /**
     * A job that ends on its own while the cancel is on its way: the runner writes a done status and no
     * acknowledgement. The cancel must be answered at once, not after the 5 s ack wait, and not flagged.
     */
    @Test
    fun a_cancel_met_by_a_job_that_already_ended_is_answered_at_once_and_not_flagged() {
        val runner = FakeRunner(spoolIn, spoolOut, ackAt = null) { jobIn, out ->
            Thread {
                var polls = 0
                while (polls < 1_000 && !File(jobIn, "cancel").exists()) {
                    LockSupport.parkNanos(10_000_000L)
                    polls++
                }
                if (File(jobIn, "cancel").exists()) {
                    writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
                }
            }.apply { isDaemon = true }.start()
        }
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, ackWaitNanos = 5_000_000_000L)
        val started = System.nanoTime()
        assertTrue("the cancellation must be rethrown", cancelledRun(runner, trainer) != null)
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
        assertTrue("the answer must end the cancel at once, not after the ack wait: $elapsedMillis ms", elapsedMillis < 3_000L)
        assertFalse("a job that ended on its own is not a runner that missed the cancel", trainer.unresponsiveAfterCancel)
        assertFalse(output.exists())
    }

    /** True when the mkfifo command makes a FIFO at [path]. Test-only: the scan covers the main sources only. */
    private fun mkfifo(path: File): Boolean =
        try {
            ProcessBuilder("mkfifo", path.absolutePath).start().waitFor() == 0
        } catch (_: IOException) {
            false
        }

    /**
     * The status is a FIFO that appears after the type check. [attributesOf] reports an ordinary file for
     * it, which is the swap between the check and the open. The open blocks in the kernel until a writer
     * comes, so the call must still return by the open timeout. A status that cannot be opened in time
     * means the runner did not answer: RUNNER_UNRESPONSIVE. The alias (a second name for the same FIFO)
     * lets the test open a writer after the service has deleted the job folder, which unblocks the
     * abandoned read. A version without the bound hangs, because withTimeout cannot stop a blocked open.
     */
    @Test
    fun a_status_fifo_swapped_in_after_the_type_check_is_unresponsive_within_the_open_timeout() {
        val probe = File(root, "mkfifo-probe")
        assumeTrue("mkfifo must be available for this test", mkfifo(probe))
        probe.delete()
        val regular = File(root, "regular-source").apply { writeText("x") }
        val ordinary = Files.readAttributes(regular.toPath(), BasicFileAttributes::class.java)
        val alias = File(root, "fifo-alias")
        var fifoMade = false
        val runner = FakeRunner(spoolIn, spoolOut) { _, out ->
            val fifo = File(out, "status")
            fifoMade = mkfifo(fifo)
            if (fifoMade) Files.createLink(alias.toPath(), fifo.toPath())
        }
        runner.start()
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, openTimeoutMillis = 300L, attributesOf = { ordinary })
        val outcome = try {
            runBlocking { withTimeout(3_000) { trainer.train(input, output) } }
        } finally {
            runner.stop()
            // A daemon writer unblocks the abandoned read; it cannot hang the test if no reader is blocked.
            val writer = Thread { if (alias.exists()) FileOutputStream(alias).close() }
            writer.isDaemon = true
            writer.start()
            writer.join(2_000)
        }
        assertTrue("the status FIFO must be made", fifoMade)
        assertEquals("a status that cannot be opened in time means the runner did not answer", TrainerOutcome.RUNNER_UNRESPONSIVE, outcome)
        assertFalse(output.exists())
    }

    /**
     * The archive is a FIFO that appears after the type check, and the status is a normal done with exit 0.
     * [attributesOf] reports an ordinary file for every path, so the archive read blocks in the kernel the
     * same way the status read does. The archive read times out, so the runner did not answer: the job is
     * RUNNER_UNRESPONSIVE and no output is written. The FIFO is made before the status, so it exists when
     * the status is seen. The alias and the daemon writer work as in the status test above.
     */
    @Test
    fun an_archive_fifo_swapped_in_after_the_type_check_is_unresponsive_within_the_open_timeout() {
        val probe = File(root, "mkfifo-probe")
        assumeTrue("mkfifo must be available for this test", mkfifo(probe))
        probe.delete()
        val regular = File(root, "regular-source").apply { writeText("x") }
        val ordinary = Files.readAttributes(regular.toPath(), BasicFileAttributes::class.java)
        val alias = File(root, "archive-fifo-alias")
        var fifoMade = false
        val runner = FakeRunner(spoolIn, spoolOut) { _, out ->
            val fifo = File(out, "model.tar.bz2")
            fifoMade = mkfifo(fifo)
            if (fifoMade) Files.createLink(alias.toPath(), fifo.toPath())
            writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
        }
        runner.start()
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, openTimeoutMillis = 300L, attributesOf = { ordinary })
        val outcome = try {
            runBlocking { withTimeout(3_000) { trainer.train(input, output) } }
        } finally {
            runner.stop()
            // A daemon writer unblocks the abandoned read; it cannot hang the test if no reader is blocked.
            val writer = Thread { if (alias.exists()) FileOutputStream(alias).close() }
            writer.isDaemon = true
            writer.start()
            writer.join(2_000)
        }
        assertTrue("the archive FIFO must be made", fifoMade)
        assertEquals("an archive that cannot be opened in time means the runner did not answer", TrainerOutcome.RUNNER_UNRESPONSIVE, outcome)
        assertFalse(output.exists())
    }

    /**
     * Control: a status that exists but is not one exact status is still a refusal, so the job is FAILED and
     * not RUNNER_UNRESPONSIVE. A malformed answer is not the same thing as a runner that did not answer.
     */
    @Test
    fun a_malformed_status_is_still_failed_and_not_unresponsive() {
        val outcome = runSpool { _, out -> writeAtomic(File(out, "status"), "garbage") }
        assertEquals("a malformed status is a refusal, not a runner that did not answer", TrainerOutcome.FAILED, outcome)
        assertFalse(output.exists())
    }

    /**
     * Spies on the seams of hideThenDelete, recording one list in call order. The move comes first; its source
     * is the job's own name and its target is a dot name. deleteFn sees only the dot name, and at its first call
     * the job's own name is neither present nor listed in the spool.
     */
    @Test
    fun hide_then_delete_moves_the_job_to_a_dot_name_and_deletes_only_that_name() {
        val jobId = "a".repeat(32)
        val job = File(spoolIn, jobId).apply { File(this, "input").mkdirs(); File(this, "job.json").writeText("{}") }
        val events = ArrayList<String>()
        val moves = ArrayList<Pair<Path, Path>>()
        val deleted = ArrayList<String>()
        var visibleAtFirstDelete: Boolean? = null
        hideThenDelete(
            job,
            moveFn = { source, target ->
                events.add("move")
                moves.add(source to target)
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
            },
            deleteFn = { doomed ->
                if (visibleAtFirstDelete == null) {
                    visibleAtFirstDelete = job.exists() || spoolIn.list().orEmpty().contains(jobId)
                }
                events.add("delete")
                deleted.add(doomed.name)
                deleteTreeNoFollow(doomed)
            },
        )
        assertEquals("the move comes first, then one delete", listOf("move", "delete"), events)
        assertEquals("the move's source is the job's own name", jobId, moves.single().first.fileName.toString())
        val targetName = moves.single().second.fileName.toString()
        assertTrue("the move's target is a dot name: $targetName", targetName.startsWith(".gone-") && targetName.endsWith(".tmp"))
        assertEquals("deleteFn sees only the dot name, never the job's name", listOf(targetName), deleted)
        assertEquals("at the first delete the job's name is absent and not listed", false, visibleAtFirstDelete)
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
    }

    /** When the move fails, the job is deleted under its own name: the folder is never left behind. */
    @Test
    fun hide_then_delete_falls_back_to_deleting_the_job_under_its_own_name_when_the_move_fails() {
        val jobId = "e".repeat(32)
        val job = File(spoolIn, jobId).apply { File(this, "input").mkdirs(); File(this, "job.json").writeText("{}") }
        val deleted = ArrayList<String>()
        hideThenDelete(
            job,
            moveFn = { _, _ -> throw IOException("simulated refusal of the rename") },
            deleteFn = { doomed ->
                deleted.add(doomed.name)
                deleteTreeNoFollow(doomed)
            },
        )
        assertEquals("the fallback deletes the original root", listOf(jobId), deleted)
        assertFalse("the job folder must not be left behind", job.exists())
    }

    /** A name that is absent is left alone: neither the move nor the delete is called. */
    @Test
    fun hide_then_delete_of_an_absent_name_calls_nothing() {
        var called = false
        hideThenDelete(
            File(spoolIn, "b".repeat(32)),
            moveFn = { _, _ -> called = true },
            deleteFn = { called = true },
        )
        assertFalse(called)
    }

    /**
     * Fifty jobs in a row against a watcher that polls every millisecond: no visible job folder may lack
     * job.json. The watcher samples the spool, so this detects a violation; it does not prove there is none.
     */
    @Test
    fun no_visible_job_folder_lacks_job_json_across_fifty_rounds() {
        val runner = FakeRunner(spoolIn, spoolOut, pollNanos = 1_000_000L) { _, out ->
            writeAtomic(File(out, "model.tar.bz2"), "archive-bytes")
            writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
        }
        runner.start()
        try {
            val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20)
            repeat(50) {
                assertEquals(TrainerOutcome.WROTE_ARCHIVE, runBlocking { trainer.train(input, output) })
            }
        } finally {
            runner.stop()
        }
        assertEquals("every visible job folder must carry job.json", emptyList<String>(), runner.violations.toList())
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals(emptyList<String>(), spoolOut.listFiles { f -> f.isDirectory }.orEmpty().map { it.name })
    }

    /** A hidden leftover of hideThenDelete from an earlier run is swept at start-up, in either spool folder. */
    @Test
    fun a_hidden_gone_leftover_is_swept_at_start_up_in_both_spool_folders() {
        val inLeft = File(spoolIn, ".gone-${"c".repeat(32)}.tmp").apply { mkdirs(); File(this, "job.json").writeText("{}") }
        val outLeft = File(spoolOut, ".gone-${"d".repeat(32)}.tmp").apply { mkdirs(); File(this, "status").writeText("{}") }
        runBlocking { sweepSpool(spoolIn, spoolOut) }
        assertFalse("a leftover in the input folder must be swept", inLeft.exists())
        assertFalse("a leftover in the output folder must be swept", outLeft.exists())
    }

    /** The input is over the total cap: refused before anything is staged, and the spool stays empty. */
    @Test
    fun an_input_over_the_total_cap_is_refused_before_anything_is_copied() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, maxInputFiles = 2, maxInputFileBytes = 9L, maxInputBytes = 17L)
        val outcome = runBlocking { trainer.train(input, output) }
        assertEquals(TrainerOutcome.INPUT_REFUSED, outcome)
        assertEquals("nothing may be staged in the spool", emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals("nothing may be published in the spool", emptyList<String>(), spoolOut.list().orEmpty().toList())
        assertFalse(output.exists())
    }

    /** The input has more files than the count cap: refused before anything is staged. */
    @Test
    fun an_input_over_the_count_cap_is_refused_before_anything_is_copied() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, maxInputFiles = 1)
        assertEquals(TrainerOutcome.INPUT_REFUSED, runBlocking { trainer.train(input, output) })
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals(emptyList<String>(), spoolOut.list().orEmpty().toList())
    }

    /** One input file is over the per-file cap (9 bytes each): refused before anything is staged. */
    @Test
    fun an_input_file_over_the_per_file_cap_is_refused_before_anything_is_copied() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, maxInputFileBytes = 8L)
        assertEquals(TrainerOutcome.INPUT_REFUSED, runBlocking { trainer.train(input, output) })
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals(emptyList<String>(), spoolOut.list().orEmpty().toList())
    }

    /** Control: an input exactly at all three caps (2 files, 9 bytes each, 18 in total) is staged and run. */
    @Test
    fun an_input_exactly_at_the_caps_is_staged_and_the_job_runs() {
        val runner = FakeRunner(spoolIn, spoolOut) { _, out ->
            writeAtomic(File(out, "model.tar.bz2"), "archive-bytes")
            writeAtomic(File(out, "status"), """{"state":"done","exit":0}""")
        }
        runner.start()
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20, maxInputFiles = 2, maxInputFileBytes = 9L, maxInputBytes = 18L)
        val outcome = try {
            runBlocking { trainer.train(input, output) }
        } finally {
            runner.stop()
        }
        assertEquals("an input at the caps is within them", TrainerOutcome.WROTE_ARCHIVE, outcome)
        assertEquals(emptyList<String>(), runner.violations.toList())
    }

    // -----------------------------------------------------------------------
    // Heartbeat-rule tests. Deterministic through the clock seam:
    // silent(submittedAt, nowMillis) is called with injected values, so no
    // Thread.sleep, no real waiting, no wall-clock reliance.
    // -----------------------------------------------------------------------

    /**
     * Case B. The heartbeat is read with NOFOLLOW_LINKS and an isRegularFile guard, so a
     * symlinked .alive cannot fake freshness: it reads as silence from the moment of sending. The pair
     * proves the guard both ways - a symlink is silence, a regular fresh .alive is not.
     */
    @Test
    fun a_symlinked_alive_counts_as_silence_while_a_regular_fresh_alive_does_not() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20)
        val submit = 0L
        val freshMtime = 25_000L
        val nowPastThreshold = 31_000L

        // Half 1: .alive is a symlink to a regular file with a fresh mtime. NOFOLLOW_LINKS reads the
        // link's own attributes, isRegularFile is false, so aliveMillis() is null and silence is
        // measured from submittedAt: 31 s past submit is silent.
        val freshTarget = File(spoolOut, "fresh-target").apply {
            writeText("x")
            setLastModified(freshMtime)
        }
        Files.createSymbolicLink(File(spoolOut, ".alive").toPath(), freshTarget.toPath())
        assertEquals("a symlinked .alive must count as silence even when its target is fresh",
            true, trainer.silent(submit, nowPastThreshold))

        // Half 2: .alive is a regular file with the same fresh mtime. It is not silence.
        Files.deleteIfExists(File(spoolOut, ".alive").toPath())
        File(spoolOut, ".alive").apply {
            writeText("")
            setLastModified(freshMtime)
        }
        assertEquals("a regular fresh .alive must not be silence",
            false, trainer.silent(submit, nowPastThreshold))
    }

    /**
     * Case D. When .alive is deleted mid-job, aliveMillis() returns null and lastSeen falls
     * back to submittedAt, so silence is measured from the moment of sending, not from now.
     */
    @Test
    fun a_deleted_alive_measures_silence_from_submit_and_not_from_now() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20)
        val submit = 1_000_000L

        // 31 s past submit is silent: the silence clock is anchored at submit.
        assertEquals("with .alive deleted, 31 s past submit is silent (measured from submit)",
            true, trainer.silent(submit, submit + 31_000L))
        // 10 s past submit is not yet silent: the threshold is measured from submit, not from now.
        assertEquals("with .alive deleted, 10 s past submit is not yet silent",
            false, trainer.silent(submit, submit + 10_000L))
    }

    /**
     * Case A. The stale limit is 30_000 ms and the rule is strictly greater, so silence begins
     * past the threshold, not at it. With no .alive in the fresh spool, lastSeen falls back to submittedAt,
     * so the boundary is pure injected-clock arithmetic: 29_999 and 30_000 are not silent, 30_001 is.
     */
    @Test
    fun the_thirty_second_limit_is_strict_and_silence_starts_past_it() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20)
        val submit = 0L
        // No .alive exists, so lastSeen = submittedAt; nowMillis is injected, so no wall clock is read.
        assertEquals("29_999 ms past submit is below the 30 s limit, not silent",
            false, trainer.silent(submit, 29_999L))
        assertEquals("exactly 30_000 ms past submit is the limit itself, not silent (the rule is strictly greater)",
            false, trainer.silent(submit, 30_000L))
        assertEquals("30_001 ms past submit is past the limit, silent",
            true, trainer.silent(submit, 30_001L))
    }

    /**
     * Case C. A future-dated .alive is ignored while it is ahead of the clock: the bound in silent()
     * keeps only mtimes that are not in the future, so lastSeen falls back to submit and a dead job
     * with a future heartbeat is reclaimed on the normal 30 s limit. At now == mtime the heartbeat is
     * kept (it is not ahead); silence begins at mtime + 30_001. This test pins that bound.
     */
    @Test
    fun a_future_dated_alive_is_ignored_while_it_is_ahead_of_the_clock() {
        val trainer = SpoolTrainer(spoolIn, spoolOut, 30, 0, 20)
        val submit = 0L
        val futureMtime = 3_600_000L   // one hour ahead of submit
        val alive = File(spoolOut, ".alive")
        alive.writeText("")
        alive.setLastModified(futureMtime)
        // The heartbeat is a regular file dated ahead of the clock, so silent() filters it out: lastSeen
        // falls back to submit, and 31 s past submit is silent.
        assertEquals("a future-dated .alive is ignored: lastSeen falls back to submit, 31 s past the limit",
            true, trainer.silent(submit, submit + 31_000L))
        // An hour past submit the clock has reached the heartbeat's time: it is no longer ahead, so it
        // counts, and no time has passed since it.
        assertEquals("at now == mtime the heartbeat is no longer ahead of the clock, so it is kept",
            false, trainer.silent(submit, submit + 3_600_000L))
        // Once the heartbeat is kept, silence begins when the clock passes its time plus the limit.
        assertEquals("silence begins only once the clock passes the future mtime plus the limit",
            true, trainer.silent(submit, futureMtime + 30_001L))
    }
}
