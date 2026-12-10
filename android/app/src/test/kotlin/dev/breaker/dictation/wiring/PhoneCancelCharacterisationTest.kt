package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CHARACTERISATION of the current code, before any production edit. Each test runs the take through the
 * real use case, runner and on-device engine, prints the numbers it saw, and asserts only what the run
 * needs in order to mean anything. The printed lines are what a commit body may claim about the phone path.
 */
private fun describe(result: FinishResult): String = when (result) {
    is FinishResult.ReadyToSend -> "ReadyToSend(text=${result.transcription.text})"
    is FinishResult.Failed -> "Failed(sentence=${result.sentence})"
}

class PhoneCancelCharacterisationTest {

    private fun msSince(fromNanos: Long): Long = (System.nanoTime() - fromNanos) / 1_000_000L

    /** The take's finish, run on one plain worker thread the way the take worker runs it. */
    private class TakeWorker(rig: CancelRig) {
        val done: CountDownLatch = CountDownLatch(1)

        @Volatile
        var outcome: String = "still running"

        private val thread: Thread = Thread(
            Runnable {
                try {
                    outcome = describe(rig.runner.finish())
                } catch (e: Throwable) {
                    outcome = "threw ${e.javaClass.name}"
                } finally {
                    done.countDown()
                }
            },
            "characterisation-take-worker",
        )

        init {
            thread.isDaemon = true
        }

        fun start() {
            thread.start()
        }

        fun interrupt() {
            thread.interrupt()
        }
    }

    @Test
    fun `P1 an interrupt of the take worker during a held on-device decode is printed as measured`() {
        val rig = CancelRig(FailingServer())
        try {
            rig.recordOneFrame()
            val worker = TakeWorker(rig)
            worker.start()
            assertTrue(
                "app: the phone decode must start before the interrupt",
                rig.recognizer.entered.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS),
            )

            val interruptedAt = System.nanoTime()
            worker.interrupt()
            val returnedWhileHeld = worker.done.await(2, TimeUnit.SECONDS)
            println("P1 (a) worker returned while the decode was still held: $returnedWhileHeld; ms since interrupt: ${msSince(interruptedAt)}")

            rig.recognizer.release.countDown()
            assertTrue(
                "app: the take worker must end within the bound once the decode is released",
                worker.done.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS),
            )
            println("P1 (a) ms from interrupt to worker return, decode released at the 2 s mark: ${msSince(interruptedAt)}")
            println("P1 (b) take worker ends with: ${worker.outcome}")
            println("P1 (c) recognizer decodes: ${rig.recognizer.decodes}; releases: ${rig.recognizer.releases}; loader loads: ${rig.loader.loads}")

            val second: SttResult = rig.phone.transcribe(rig.phoneRequest())
            println("P1 (d) a new decode after the release answers: $second; decodes now: ${rig.recognizer.decodes}")
        } finally {
            rig.close()
        }
    }

    @Test
    fun `P2 an interrupt during a server wait that re-arms the flag is printed as measured`() {
        val server = InterruptibleServer()
        val rig = CancelRig(server)
        try {
            // The phone is pre-released: if a phone decode starts it returns at once and only the count shows it.
            rig.recognizer.release.countDown()
            rig.recordOneFrame()
            val worker = TakeWorker(rig)
            worker.start()
            assertTrue(
                "app: the server attempt must start before the interrupt",
                server.entered.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS),
            )

            val interruptedAt = System.nanoTime()
            worker.interrupt()
            val returned = worker.done.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS)
            println("P2 (a) worker returned within the bound: $returned; ms since interrupt: ${msSince(interruptedAt)}")
            println("P2 (b) take worker ends with: ${worker.outcome}")
            println("P2 (c) server calls: ${server.calls}; server saw the interrupt: ${server.interruptSeen}")
            println("P2 (d) phone loader loads (0 means the phone was never called): ${rig.loader.loads}; phone decodes: ${rig.recognizer.decodes}")
            assertTrue("app: the take worker must end within the bound after the interrupt", returned)
        } finally {
            rig.close()
        }
    }
}
