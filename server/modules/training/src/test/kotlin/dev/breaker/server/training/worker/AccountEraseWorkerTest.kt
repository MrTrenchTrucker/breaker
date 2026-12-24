package dev.breaker.server.training.worker

import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.store.ClaimedJob
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.store.eraseRows
import dev.breaker.server.training.trainer.SpoolTrainer
import dev.breaker.server.training.trainer.Trainer
import dev.breaker.server.training.trainer.TrainerOutcome
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState
import dev.breaker.shared.api.TrainingKind
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val ALICE = 11L
private const val BOB = 22L

/** The erase of an account against the running job, the work folders and the spool. */
class AccountEraseWorkerTest {
    private val pair = Fixtures.store()
    private val store: TrainingStore = pair.first
    private val work: File = Files.createTempDirectory("erase-work").toFile()
    private val spool: File = Files.createTempDirectory("erase-spool").toFile()

    @After
    fun close() {
        pair.second.close()
        work.deleteRecursively()
        spool.deleteRecursively()
    }

    /** The first run waits until it is stopped; every later run writes a good archive. */
    private class WaitingTrainer : Trainer {
        val started = CompletableDeferred<File>()

        override suspend fun train(input: File, output: File): TrainerOutcome {
            if (started.complete(input)) awaitCancellation()
            output.writeBytes(Fixtures.archive())
            return TrainerOutcome.WROTE_ARCHIVE
        }
    }

    /** Does not stop until [release] is completed. */
    private class StubbornTrainer : Trainer {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun train(input: File, output: File): TrainerOutcome = withContext(NonCancellable) {
            started.complete(Unit)
            release.await()
            TrainerOutcome.FAILED
        }
    }

    private fun startFilledJob(account: Long): String = runBlocking {
        for (i in 1..10) {
            store.putSample(account, TrainingKind.WAKE, "w$i", Fixtures.wav())
            store.putSample(account, TrainingKind.SEND, "s$i", Fixtures.wav())
        }
        store.startJob(account).status.jobId
    }

    private suspend fun until(what: String, condition: suspend () -> Boolean) {
        withTimeout(10_000) { while (!condition()) delay(10) }
        assertTrue(what, condition())
    }

    private suspend fun withLoop(worker: TrainingWorker, block: suspend () -> Unit) = kotlinx.coroutines.coroutineScope {
        val loop = launch(Dispatchers.Default) { worker.run() }
        try {
            withTimeout(20_000) { block() }
        } finally {
            loop.cancelAndJoin()
        }
    }

    @Test
    fun a_running_job_is_stopped_its_folder_goes_and_the_next_account_job_runs_to_its_end() = runBlocking {
        startFilledJob(ALICE)
        val bobJob = startFilledJob(BOB)
        val trainer = WaitingTrainer()
        val worker = TrainingWorker(store, trainer, work)
        withLoop(worker) {
            val folder = trainer.started.await().parentFile
            assertTrue("the clips are on disk while the trainer runs", folder.exists())
            assertTrue(eraseEverything(store, worker, ALICE, false))
            assertFalse("the work folder of the erased job is gone", folder.exists())
            until("the next job ends done") { store.jobStatus(BOB, bobJob)!!.state == TrainingJobState.DONE }
        }
    }

    @Test
    fun a_trainer_that_does_not_stop_in_time_answers_false_and_a_later_call_true() = runBlocking {
        startFilledJob(ALICE)
        val trainer = StubbornTrainer()
        val worker = TrainingWorker(store, trainer, work)
        withLoop(worker) {
            try {
                trainer.started.await()
                assertFalse("the job still runs", eraseEverything(store, worker, ALICE, true))
                assertFalse("and it is still the one in hand", eraseEverything(store, worker, ALICE, true))
                trainer.release.complete(Unit)
                assertTrue(eraseEverything(store, worker, ALICE, true))
                assertEquals(0, work.listFiles()!!.size)
            } finally {
                trainer.release.complete(Unit)
            }
        }
    }

    @Test
    fun a_job_that_is_stopped_while_its_row_is_still_there_ends_failed_and_the_queue_goes_on() = runBlocking {
        val first = startFilledJob(ALICE)
        val bobJob = startFilledJob(BOB)
        val trainer = WaitingTrainer()
        val worker = TrainingWorker(store, trainer, work)
        withLoop(worker) {
            trainer.started.await()
            assertTrue(worker.stopJobOf(ALICE))
            until("the row is not left running") { store.jobStatus(ALICE, first)!!.state == TrainingJobState.FAILED }
            assertEquals(TrainingJobFailure.TRAINING_ERROR, store.jobStatus(ALICE, first)!!.failure)
            until("the next job ends done") { store.jobStatus(BOB, bobJob)!!.state == TrainingJobState.DONE }
        }
    }

    @Test
    fun stopping_another_account_leaves_the_running_job_alone() = runBlocking {
        val job = startFilledJob(ALICE)
        val trainer = WaitingTrainer()
        val worker = TrainingWorker(store, trainer, work)
        withLoop(worker) {
            val input = trainer.started.await()
            assertTrue(worker.stopJobOf(BOB))
            assertTrue(input.exists())
            assertEquals(TrainingJobState.RUNNING, store.jobStatus(ALICE, job)!!.state)
        }
    }

    @Test
    fun with_the_spool_trainer_nothing_of_the_job_is_left_in_the_spool() = runBlocking {
        startFilledJob(ALICE)
        val spoolIn = File(spool, "in").apply { mkdirs() }
        val spoolOut = File(spool, "out").apply { mkdirs() }
        val trainer = SpoolTrainer(spoolIn, spoolOut, 60, pollMillis = 10, ackWaitNanos = 500_000_000L)
        val worker = TrainingWorker(store, trainer, work)
        fun visibleJobs() = spoolIn.listFiles().orEmpty().filter { !it.name.startsWith(".") }
        withLoop(worker) {
            val runner = launch(Dispatchers.IO) {
                val answered = HashSet<String>()
                while (true) {
                    for (job in visibleJobs()) {
                        if (File(job, "cancel").exists() && answered.add(job.name)) {
                            val out = File(spoolOut, job.name).apply { mkdirs() }
                            File(out, "cancel_ack").createNewFile()
                        }
                    }
                    delay(10)
                }
            }
            try {
                until("the job reaches the spool") { visibleJobs().isNotEmpty() }
                assertTrue(eraseEverything(store, worker, ALICE, false))
            } finally {
                runner.cancelAndJoin()
            }
            assertEquals(emptyList<String>(), spoolIn.walk().filter { it.isFile }.map { it.name }.toList())
            assertEquals(emptyList<String>(), spoolOut.walk().filter { it.isFile }.map { it.name }.toList())
            assertEquals(0, work.listFiles()!!.size)
        }
    }

    @Test
    fun an_erase_between_the_claim_and_the_samples_ends_quietly_and_the_trainer_never_runs() = runBlocking {
        startFilledJob(ALICE)
        val trainer = WaitingTrainer()
        lateinit var worker: TrainingWorker
        val erasing = object : WorkerStore by store {
            override suspend fun claimNext(): ClaimedJob? =
                store.claimNext()?.also { assertTrue(eraseEverything(store, worker, it.accountId, false)) }
        }
        worker = TrainingWorker(erasing, trainer, work, failRetryMillis = 1L)
        val logger = Logger.getLogger("dev.breaker.server.training.worker")
        val seen = CopyOnWriteArrayList<String>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                seen.add(record.getMessage())
            }

            override fun flush() {}

            override fun close() {}
        }
        logger.addHandler(handler)
        try {
            withTimeout(10_000) { worker.drain() }
        } finally {
            logger.removeHandler(handler)
        }
        assertFalse("no sample reaches the trainer", trainer.started.isCompleted)
        assertEquals(listOf("training job ended: too_few_samples"), seen.toList())
        assertEquals(0, work.listFiles()!!.size)
    }

    @Test
    fun finishing_a_job_whose_row_is_gone_is_quiet_and_another_state_still_fails() = runBlocking {
        startFilledJob(ALICE)
        val claimed = store.claimNext()!!
        store.eraseRows(ALICE, false)
        assertFalse(store.finishDone(claimed, Fixtures.archive(), "ab".repeat(32), 20))
        store.finishFailed(claimed, TrainingJobFailure.TRAINING_ERROR)
        assertNull(store.jobStatus(ALICE, claimed.jobId))

        startFilledJob(BOB)
        val other = store.claimNext()!!
        store.finishFailed(other, TrainingJobFailure.TRAINING_ERROR)
        try {
            store.finishFailed(other, TrainingJobFailure.TRAINING_ERROR)
            fail("a row that is not running is still a fault")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun the_erase_removes_the_work_folders_of_the_account_jobs_only() = runBlocking {
        val mine = File(work, startFilledJob(ALICE))
        val theirs = File(work, startFilledJob(BOB))
        for (folder in listOf(mine, theirs)) File(folder, "input/wake").apply { mkdirs() }.resolve("w1.wav").writeText("clip")
        val worker = TrainingWorker(store, WaitingTrainer(), work)
        assertTrue(eraseEverything(store, worker, ALICE, false))
        assertFalse(mine.exists())
        assertTrue(theirs.exists())
    }

    @Test
    fun job_folders_left_by_a_stopped_process_are_gone_before_the_first_claim() = runBlocking {
        val left = File(work, "job-0123456789abcdef")
        File(left, "input/wake").apply { mkdirs() }.resolve("w1.wav").writeText("clip")
        val outside = File(spool, "outside").apply { mkdirs() }
        File(outside, "keep.wav").writeText("clip")
        val link = File(work, "job-00000000000000aa")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        val other = File(work, "other").apply { mkdirs() }

        val atFirstClaim = CompletableDeferred<Boolean>()
        val watching = object : WorkerStore by store {
            override suspend fun claimNext(): ClaimedJob? {
                atFirstClaim.complete(left.exists())
                return null
            }
        }
        withLoop(TrainingWorker(watching, WaitingTrainer(), work)) {
            assertFalse("the folder must be gone before the worker begins", atFirstClaim.await())
        }
        assertTrue("a link is not followed", File(outside, "keep.wav").exists())
        assertTrue("a link is left alone", Files.isSymbolicLink(link.toPath()))
        assertTrue("another name is left alone", other.exists())
    }
}
