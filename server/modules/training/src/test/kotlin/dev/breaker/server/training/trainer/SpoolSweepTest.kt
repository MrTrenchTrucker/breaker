package dev.breaker.server.training.trainer

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The start-up sweep, on real temp folders. The job names are the 32 hex digits SpoolTrainer gives a
 * job. The links point at a folder outside the spool; the sweep must never follow them.
 */
class SpoolSweepTest {
    private val root: File = Files.createTempDirectory("spool-sweep-test").toFile()
    private val spoolIn = File(root, "in").apply { mkdirs() }
    private val spoolOut = File(root, "out").apply { mkdirs() }
    private val outside = File(root, "outside").apply { mkdirs() }

    private val jobA = "0123456789abcdef0123456789abcdef"
    private val jobB = "fedcba9876543210fedcba9876543210"
    private val orphan = "0".repeat(31) + "1"
    private val linked = "1".repeat(32)
    private val staged = "." + "2".repeat(32) + ".tmp"

    @After
    fun clean() {
        root.deleteRecursively()
    }

    private fun plant(path: String, text: String = "x"): File =
        File(root, path).apply {
            parentFile.mkdirs()
            writeText(text)
        }

    @Test
    fun the_sweep_removes_jobs_staging_and_orphans_and_leaves_links_and_other_names() {
        plant("in/$jobA/job.json", """{"version":1,"timeout_s":30}""")
        plant("in/$jobA/input/a.wav")
        plant("out/$jobA/model.tar.bz2")
        plant("in/$staged/input/a.wav")
        plant("out/$orphan/model.tar.bz2")
        plant("outside/keep.txt")
        plant("out/.alive")
        plant("in/keepme/x.txt")
        Files.createSymbolicLink(File(spoolIn, linked).toPath(), outside.toPath())

        val sawCancel = AtomicBoolean(false)
        val started = System.nanoTime()
        runBlocking {
            val runner = launch(Dispatchers.Default) {
                val cancel = File(spoolIn, "$jobA/cancel")
                while (!cancel.exists()) {
                    delay(5)
                }
                sawCancel.set(true)
                plant("out/$jobA/cancel_ack", "")
            }
            sweepSpool(spoolIn, spoolOut)
            runner.cancelAndJoin()
        }
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000L

        assertTrue("the runner must have seen the cancel file before the job folders were deleted", sawCancel.get())
        assertTrue("the sweep must return long before the 10 s ack wait: $elapsedMillis ms", elapsedMillis < 5_000L)
        assertFalse("the job's input folder must be deleted", File(spoolIn, jobA).exists())
        assertFalse("the job's output folder must be deleted", File(spoolOut, jobA).exists())
        assertFalse("the staging folder must be deleted", File(spoolIn, staged).exists())
        assertFalse("the output-only orphan must be deleted", File(spoolOut, orphan).exists())
        assertTrue("the link must be left in place", Files.exists(File(spoolIn, linked).toPath(), LinkOption.NOFOLLOW_LINKS))
        assertFalse("the link must not be followed: no cancel file in its target", File(outside, "cancel").exists())
        assertTrue("the link's target must survive", File(outside, "keep.txt").isFile)
        assertTrue("the heartbeat file must be left alone", File(spoolOut, ".alive").isFile)
        assertTrue("a folder with another name must be left alone", File(spoolIn, "keepme/x.txt").isFile)
    }

    @Test
    fun a_job_with_no_answer_is_deleted_after_the_short_wait() {
        plant("in/$jobB/input/a.wav")
        plant("out/$jobB/model.tar.bz2")
        runBlocking { sweepSpool(spoolIn, spoolOut, ackWaitMillis = 50L, pollMillis = 10L) }
        assertFalse("the input folder must be deleted without an answer", File(spoolIn, jobB).exists())
        assertFalse("the output folder must be deleted without an answer", File(spoolOut, jobB).exists())
    }

    @Test
    fun empty_or_missing_spool_folders_do_not_fail() {
        runBlocking { sweepSpool(spoolIn, spoolOut) }
        assertEquals(emptyList<String>(), spoolIn.list().orEmpty().toList())
        assertEquals(emptyList<String>(), spoolOut.list().orEmpty().toList())
        runBlocking { sweepSpool(File(root, "missing-in"), File(root, "missing-out")) }
        assertFalse(File(root, "missing-in").exists())
    }

    /** A pre-start pair with no answer gets its cancel file first, and only then is it deleted. */
    @Test
    fun a_pre_start_pair_is_asked_to_stop_before_its_folders_are_deleted() {
        plant("in/$jobB/input/a.wav")
        plant("out/$jobB/model.tar.bz2")
        val sawCancel = AtomicBoolean(false)
        runBlocking {
            val watcher = launch(Dispatchers.Default) {
                val cancel = File(spoolIn, "$jobB/cancel")
                while (!cancel.exists()) {
                    delay(2)
                }
                sawCancel.set(true)
            }
            sweepSpool(spoolIn, spoolOut, ackWaitMillis = 300L, pollMillis = 10L)
            watcher.cancelAndJoin()
        }
        assertTrue("the cancel file must exist while the pair is still on disk", sawCancel.get())
        assertFalse("the pre-start input folder must be deleted", File(spoolIn, jobB).exists())
        assertFalse("the pre-start output folder must be deleted", File(spoolOut, jobB).exists())
    }

    /** An output folder with no input folder is an orphan and is deleted. */
    @Test
    fun an_output_only_orphan_is_deleted() {
        plant("out/$orphan/model.tar.bz2")
        runBlocking { sweepSpool(spoolIn, spoolOut) }
        assertFalse("the output-only orphan must be deleted", File(spoolOut, orphan).exists())
    }

    /** A hidden staging folder is deleted. */
    @Test
    fun a_staging_folder_is_deleted() {
        plant("in/$staged/input/a.wav")
        runBlocking { sweepSpool(spoolIn, spoolOut) }
        assertFalse("the staging folder must be deleted", File(spoolIn, staged).exists())
    }

    /** A link is left in place and never followed; a folder with another name is left alone. */
    @Test
    fun links_and_unknown_names_are_left_alone() {
        plant("outside/keep.txt")
        Files.createSymbolicLink(File(spoolIn, linked).toPath(), outside.toPath())
        plant("in/keepme/x.txt")
        plant("out/keepme/y.txt")
        plant("out/.alive")
        runBlocking { sweepSpool(spoolIn, spoolOut) }
        assertTrue("the link must be left in place", Files.exists(File(spoolIn, linked).toPath(), LinkOption.NOFOLLOW_LINKS))
        assertTrue("the link's target must survive", File(outside, "keep.txt").isFile)
        assertTrue("an input folder with another name must be left alone", File(spoolIn, "keepme/x.txt").isFile)
        assertTrue("an output folder with another name must be left alone", File(spoolOut, "keepme/y.txt").isFile)
        assertTrue("the heartbeat file must be left alone", File(spoolOut, ".alive").isFile)
    }

    /** A job folder created after the sweep has returned is left alone; the sweep does not run again. */
    @Test
    fun a_job_folder_created_after_the_sweep_returns_is_left_alone() {
        runBlocking { sweepSpool(spoolIn, spoolOut) }
        plant("in/$jobA/job.json", """{"version":1,"timeout_s":30}""")
        plant("out/$jobA/status")
        runBlocking { delay(200) }
        assertTrue("a folder created after the sweep must be left alone", File(spoolIn, "$jobA/job.json").isFile)
        assertTrue("its output must be left alone too", File(spoolOut, "$jobA/status").isFile)
    }
}
