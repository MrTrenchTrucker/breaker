package dev.breaker.dictation.host

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SerialBackground.interruptRunning] stops the block that is running now, and only that block. One worker
 * per test; every wait is bounded by five seconds and fails by name when it runs out.
 */
internal class SerialBackgroundInterruptTest {

    private val bound: Long = 5L

    /** Submits a block that reports the interrupt flag it starts with, and waits, bounded, until it has run. */
    private fun SerialBackground.interruptFlagAtStart(): Boolean {
        val ran = CountDownLatch(1)
        var flag = true
        submit {
            flag = Thread.currentThread().isInterrupted
            ran.countDown()
        }
        assertTrue("app: a later block must run", ran.await(bound, TimeUnit.SECONDS))
        return flag
    }

    @Test
    fun `a block that is running sees the interrupt when interruptRunning is called`() {
        val worker = SerialBackground("breaker-interrupt-test")
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val done = CountDownLatch(1)
        var sawInterrupt = false
        worker.submit {
            try {
                started.countDown()
                // A bounded wait: the interrupt ends it by throwing; the bound is a safety net only.
                gate.await(bound, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                sawInterrupt = true
            } finally {
                done.countDown()
            }
        }
        assertTrue("app: the block must start", started.await(bound, TimeUnit.SECONDS))
        worker.interruptRunning()
        assertTrue("app: the interrupted block must end", done.await(bound, TimeUnit.SECONDS))
        assertTrue("app: the running block must see the interrupt", sawInterrupt)
    }

    // The flag is clean here because the thread pool's runWorker clears it before every task, not because FutureTask does (it does not on JDK 25).
    @Test
    fun `the next block starts with the interrupt flag clear after an interrupted block`() {
        val worker = SerialBackground("breaker-interrupt-test")
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val done = CountDownLatch(1)
        worker.submit {
            try {
                started.countDown()
                gate.await(bound, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                // The block ends here; the flag it saw is not carried into the next block.
            } finally {
                done.countDown()
            }
        }
        assertTrue("app: the block must start", started.await(bound, TimeUnit.SECONDS))
        worker.interruptRunning()
        assertTrue("app: the interrupted block must end", done.await(bound, TimeUnit.SECONDS))
        assertFalse("app: the next block must start un-interrupted", worker.interruptFlagAtStart())
    }

    /**
     * REGRESSION GUARD. The cancelled block re-arms the flag in its own catch; the NEXT block must still start
     * with the flag clear. This pins the POOL's behaviour: ThreadPoolExecutor clears the worker's flag before
     * every block. A future move off ThreadPoolExecutor must keep the flag clean. It cannot go red on today's
     * code (no clear line exists in SerialBackground to remove; the pool does the clearing).
     */
    @Test
    fun `a cancelled block that re-arms the flag does not hand the flag to the next block`() {
        val worker = SerialBackground("breaker-interrupt-test")
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val done = CountDownLatch(1)
        worker.submit {
            try {
                started.countDown()
                gate.await(bound, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                done.countDown()
            }
        }
        assertTrue("app: the block must start", started.await(bound, TimeUnit.SECONDS))
        worker.interruptRunning()
        assertTrue("app: the re-arming block must end", done.await(bound, TimeUnit.SECONDS))
        assertFalse("app: the next block must start with the flag clear", worker.interruptFlagAtStart())
    }

    @Test
    fun `interruptRunning with nothing running does nothing and the next block runs un-interrupted`() {
        val worker = SerialBackground("breaker-interrupt-test")
        worker.interruptRunning()
        assertFalse("app: an idle worker must not start the next block interrupted", worker.interruptFlagAtStart())
    }

    @Test
    fun `interruptRunning after a block has finished does not interrupt the next block`() {
        val worker = SerialBackground("breaker-interrupt-test")
        val finished = CountDownLatch(1)
        worker.submit { finished.countDown() }
        assertTrue("app: the first block must finish", finished.await(bound, TimeUnit.SECONDS))
        // A later block on the same worker has run, so the first block's slot is already cleared.
        assertFalse("app: a block after the first must start clean", worker.interruptFlagAtStart())
        worker.interruptRunning()
        assertFalse("app: a finished block must not be interrupted by a later call", worker.interruptFlagAtStart())
    }
}
