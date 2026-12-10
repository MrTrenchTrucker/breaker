package dev.breaker.dictation.host

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SerialBackground.interruptRunning] in the start window: after a block is handed to the worker and before its
 * callable is entered. One worker per test; every wait is bounded by five seconds and fails by name when it runs out.
 */
internal class SerialBackgroundStartWindowTest {

    private val bound: Long = 5L

    @Test
    fun `a cancel in the start window does not stop the block, which runs, and the next block runs`() {
        val armed = AtomicBoolean(true)
        lateinit var worker: SerialBackground
        worker = SerialBackground("breaker-start-window-test", afterPublish = {
            // Fires once, on the worker, after the block is published and before its callable is entered.
            if (armed.compareAndSet(true, false)) worker.interruptRunning()
        })
        val flagAtStart = AtomicBoolean(true)
        val flagAfterStep = AtomicBoolean(true)
        val ran = CountDownLatch(1)
        val firstStep = CountDownLatch(1)
        firstStep.countDown()
        worker.submit {
            flagAtStart.set(Thread.currentThread().isInterrupted)
            // A bounded step: it returns at once on a clean thread and throws on an interrupted one.
            firstStep.await(bound, TimeUnit.SECONDS)
            flagAfterStep.set(Thread.currentThread().isInterrupted)
            ran.countDown()
        }
        assertTrue("app: the block cancelled in the start window must still run", ran.await(bound, TimeUnit.SECONDS))
        assertFalse("app: the block must start with the interrupt flag clear", flagAtStart.get())
        assertFalse("app: the block must not see the interrupt flag after its first step", flagAfterStep.get())
        val next = CountDownLatch(1)
        worker.submit { next.countDown() }
        assertTrue("app: the next block must run after the start-window cancel", next.await(bound, TimeUnit.SECONDS))
    }

    @Test
    fun `a cancel after the block started still interrupts it`() {
        val worker = SerialBackground("breaker-start-window-test")
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val done = CountDownLatch(1)
        worker.submit {
            try {
                started.countDown()
                // Nobody releases gate until the test's finally, so the block can only end early by the interrupt.
                gate.await(bound * 3, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                interrupted.countDown()
            } finally {
                done.countDown()
            }
        }
        try {
            assertTrue("app: the block must start", started.await(bound, TimeUnit.SECONDS))
            worker.interruptRunning()
            assertTrue("app: a block cancelled after it started must see the interrupt", interrupted.await(bound, TimeUnit.SECONDS))
            assertTrue("app: the started block must end", done.await(bound, TimeUnit.SECONDS))
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `a cancel with nothing running does nothing`() {
        val worker = SerialBackground("breaker-start-window-test")
        worker.interruptRunning()
        val flagAtStart = AtomicBoolean(true)
        val ran = CountDownLatch(1)
        worker.submit {
            flagAtStart.set(Thread.currentThread().isInterrupted)
            ran.countDown()
        }
        assertTrue("app: the next block must run after a cancel with nothing running", ran.await(bound, TimeUnit.SECONDS))
        assertFalse("app: the next block must start with the interrupt flag clear", flagAtStart.get())
    }

    @Test
    fun `an interrupt of a started block does not reach the block queued behind it`() {
        val worker = SerialBackground("breaker-start-window-test")
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val firstDone = CountDownLatch(1)
        val firstInterrupted = CountDownLatch(1)
        worker.submit {
            try {
                started.countDown()
                // Nobody releases gate until the test's finally, so the block can only end early by the interrupt.
                gate.await(bound * 3, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                // The first block ends here; only it was meant to be interrupted.
                firstInterrupted.countDown()
            } finally {
                firstDone.countDown()
            }
        }
        assertTrue("app: the first block must start", started.await(bound, TimeUnit.SECONDS))
        val flagAtStart = AtomicBoolean(true)
        val ranSecond = CountDownLatch(1)
        worker.submit {
            flagAtStart.set(Thread.currentThread().isInterrupted)
            ranSecond.countDown()
        }
        try {
            worker.interruptRunning()
            assertTrue("app: the first, started block must see its interrupt", firstInterrupted.await(bound, TimeUnit.SECONDS))
            assertTrue("app: the first, started block must end", firstDone.await(bound, TimeUnit.SECONDS))
            assertTrue("app: the block queued behind it must run", ranSecond.await(bound, TimeUnit.SECONDS))
            assertFalse("app: the block queued behind it must start un-interrupted", flagAtStart.get())
        } finally {
            gate.countDown()
        }
    }
}
