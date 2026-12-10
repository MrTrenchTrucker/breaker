package dev.breaker.dictation.host

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A block that throws. An [Exception] is dropped and the worker goes on, on the same thread. Any other
 * [Throwable] (an Error, or a bare Throwable) escapes the worker exactly as it did before the interrupt change:
 * it reaches the thread's uncaught handler once, and the next block still runs on a replacement thread.
 * Every wait is bounded by five seconds; the default uncaught handler is restored after each case.
 */
internal class SerialBackgroundThrowTest {

    private val bound: Long = 5L

    /** The throwables that reached the default uncaught handler, and a signal for the first one. */
    private class Escapes {
        val thrown: MutableList<Throwable> = CopyOnWriteArrayList()
        val first: CountDownLatch = CountDownLatch(1)
    }

    /** Runs [body] with a recording default uncaught handler, and puts the previous handler back afterwards. */
    private fun withUncaught(body: (Escapes) -> Unit) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val escapes = Escapes()
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            escapes.thrown.add(e)
            escapes.first.countDown()
        }
        try {
            body(escapes)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test
    fun `a RuntimeException is dropped and the next block runs on the same worker thread`() {
        withUncaught { escapes ->
            val worker = SerialBackground("breaker-throw-test")
            val throwingThread = AtomicReference<Thread?>(null)
            worker.submit {
                throwingThread.set(Thread.currentThread())
                throw RuntimeException("boom")
            }
            val markerThread = AtomicReference<Thread?>(null)
            val ran = CountDownLatch(1)
            worker.submit {
                markerThread.set(Thread.currentThread())
                ran.countDown()
            }
            assertTrue("app: the marker block must run after the throw", ran.await(bound, TimeUnit.SECONDS))
            assertSame("app: the same worker thread must run the next block", throwingThread.get(), markerThread.get())
            assertEquals("app: no throwable may escape the worker for an Exception", 0, escapes.thrown.size)
        }
    }

    @Test
    fun `an AssertionError escapes the worker once and the next block still runs`() {
        withUncaught { escapes ->
            val worker = SerialBackground("breaker-throw-test")
            worker.submit { throw AssertionError("err") }
            val ran = CountDownLatch(1)
            worker.submit { ran.countDown() }
            assertTrue("app: the marker block must run after the Error", ran.await(bound, TimeUnit.SECONDS))
            assertTrue("app: the Error must reach the uncaught handler", escapes.first.await(bound, TimeUnit.SECONDS))
            assertEquals("app: exactly one throwable must escape", 1, escapes.thrown.size)
            assertTrue("app: the escaped throwable must be the AssertionError", escapes.thrown[0] is AssertionError)
        }
    }

    @Test
    fun `a bare Throwable escapes the worker once and the next block still runs`() {
        withUncaught { escapes ->
            val worker = SerialBackground("breaker-throw-test")
            worker.submit { throw Throwable("t") }
            val ran = CountDownLatch(1)
            worker.submit { ran.countDown() }
            assertTrue("app: the marker block must run after the Throwable", ran.await(bound, TimeUnit.SECONDS))
            assertTrue("app: the Throwable must reach the uncaught handler", escapes.first.await(bound, TimeUnit.SECONDS))
            assertEquals("app: exactly one throwable must escape", 1, escapes.thrown.size)
            assertEquals("app: the escaped throwable must be the bare Throwable", "t", escapes.thrown[0].message)
        }
    }
}
