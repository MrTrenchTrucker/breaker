package dev.breaker.server.training.worker

import dev.breaker.server.training.Fixtures
import dev.breaker.server.training.store.TrainingStore
import dev.breaker.server.training.trainer.SpoolTrainer
import dev.breaker.shared.api.TrainingKind
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ALICE = 11L
private const val BOB = 22L
private const val MARGIN = 500L

/** The erase of an account while the trainer runner has not shown that it cleared the clips. */
class AccountEraseRunnerTest {
    private val pair = Fixtures.store()
    private val store: TrainingStore = pair.first
    private val work: File = Files.createTempDirectory("erase-runner-work").toFile()
    private val spool: File = Files.createTempDirectory("erase-runner-spool").toFile()
    private val spoolIn = File(spool, "in").apply { mkdirs() }
    private val spoolOut = File(spool, "out").apply { mkdirs() }
    private val alive = File(spoolOut, ".alive")
    private val trainer = SpoolTrainer(
        spoolIn, spoolOut, 60, pollMillis = 10, ackWaitNanos = 100_000_000L, seenMarginMillis = MARGIN,
    )
    private val worker = TrainingWorker(store, trainer, work)

    @After
    fun close() {
        pair.second.close()
        work.deleteRecursively()
        spool.deleteRecursively()
    }

    private suspend fun startFilledJob(account: Long) {
        for (i in 1..10) {
            store.putSample(account, TrainingKind.WAKE, "w$i", Fixtures.wav())
            store.putSample(account, TrainingKind.SEND, "s$i", Fixtures.wav())
        }
        store.startJob(account)
    }

    private fun visibleJobs() = spoolIn.listFiles().orEmpty().filter { !it.name.startsWith(".") }

    private fun beat(at: Long = System.currentTimeMillis()) {
        alive.createNewFile()
        assertTrue(alive.setLastModified(at))
    }

    /** What the runner does before it copies a clip. */
    private fun theRunnerTakesTheJob() = visibleJobs().forEach { assertTrue(File(spoolOut, it.name).mkdirs()) }

    /** Runs the worker until Alice's job is in the spool, then runs [block]. */
    private fun withAliceInTheSpool(block: suspend () -> Unit): Unit = runBlocking {
        startFilledJob(ALICE)
        val loop = launch(Dispatchers.Default) { worker.run() }
        try {
            withTimeout(20_000) {
                while (visibleJobs().isEmpty()) delay(10)
                block()
            }
        } finally {
            loop.cancelAndJoin()
        }
    }

    @Test
    fun a_silent_runner_keeps_the_erase_unfinished_until_it_beats_clearly_after_the_folder_went() =
        withAliceInTheSpool {
            theRunnerTakesTheJob()
            assertFalse("no acknowledgement and no sign", eraseEverything(store, worker, ALICE, false))
            assertTrue("the job folder is gone all the same", visibleJobs().isEmpty())
            val gone = System.currentTimeMillis()
            assertFalse("still no sign", eraseEverything(store, worker, ALICE, true))
            beat(gone - 60_000)
            assertFalse("a heartbeat from before the folder went", eraseEverything(store, worker, ALICE, true))
            val removedAt = trainer.leftUnansweredAt!!
            delay(MARGIN + 100)
            beat(removedAt + MARGIN)
            assertFalse("a heartbeat not clearly after it", eraseEverything(store, worker, ALICE, true))
            beat(System.currentTimeMillis() + 60_000)
            assertFalse("a heartbeat dated ahead of the clock", eraseEverything(store, worker, ALICE, true))
            assertTrue("another account is not held up", eraseEverything(store, worker, BOB, true))
            beat()
            assertTrue("the runner has seen the folder gone", eraseEverything(store, worker, ALICE, true))
            beat(gone - 60_000)
            assertTrue("and that is remembered", eraseEverything(store, worker, ALICE, true))
        }

    @Test
    fun a_job_the_runner_never_took_does_not_hold_the_erase_up() = withAliceInTheSpool {
        assertTrue("no out folder, so no clip was copied", eraseEverything(store, worker, ALICE, true))
        assertTrue(visibleJobs().isEmpty())
    }

    @Test
    fun an_acknowledged_cancel_finishes_the_erase_at_once() = withAliceInTheSpool {
        kotlinx.coroutines.coroutineScope {
            val runner = launch(Dispatchers.IO) {
                while (true) {
                    for (job in visibleJobs()) {
                        if (File(job, "cancel").exists()) {
                            File(spoolOut, job.name).apply { mkdirs() }.resolve("cancel_ack").createNewFile()
                        }
                    }
                    delay(10)
                }
            }
            try {
                assertTrue(eraseEverything(store, worker, ALICE, true))
            } finally {
                runner.cancelAndJoin()
            }
        }
    }
}
