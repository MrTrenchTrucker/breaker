package dev.breaker.dictation.stt.ondevice

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decode limit under a cap. The arithmetic is pure and is pinned through [limitWithin]. The
 * public factory [DecodeDeadline.afterAudioWithin] is checked with a real timer and bounded waits:
 * a test waits on a signal, never on a clock, and no test uses virtual time.
 */
class DecodeDeadlineWithinTest {

    @Test
    fun `no cap gives today's bound`() {
        assertEquals("no remaining value is today's bound", 33_000L, limitWithin(1_000L, null))
    }

    @Test
    fun `a cap below the bound gives the remaining time`() {
        assertEquals("5 s left gives a 5 s limit", 5_000L, limitWithin(1_000L, 5_000L))
    }

    @Test
    fun `a cap above the bound never raises the limit`() {
        assertEquals("the bound for a 60 s clip is 210 s, not 500 s", 210_000L, limitWithin(60_000L, 500_000L))
    }

    @Test
    fun `remaining exactly equal to the bound gives the bound`() {
        assertEquals("the edge keeps the bound", 33_000L, limitWithin(1_000L, 33_000L))
    }

    @Test
    fun `zero remaining gives an explicit one millisecond`() {
        assertEquals("zero left is 1 ms, not the default", 1L, limitWithin(1_000L, 0L))
    }

    @Test
    fun `negative remaining gives an explicit one millisecond`() {
        assertEquals("a negative left is 1 ms, not the default", 1L, limitWithin(1_000L, -5L))
    }

    @Test
    fun `a provider value fires the real deadline within two seconds`() {
        val fired = CountDownLatch(1)
        val handle = DecodeDeadline.afterAudioWithin { 7L }.arm(1_000L) { fired.countDown() }
        try {
            assertTrue("the 7 ms cap must fire within 2 s of real time", fired.await(2, TimeUnit.SECONDS))
        } finally {
            handle.close()
        }
    }

    @Test
    fun `a null provider value does not fire within 300 milliseconds`() {
        val fired = CountDownLatch(1)
        val handle = DecodeDeadline.afterAudioWithin { null }.arm(1_000L) { fired.countDown() }
        try {
            assertFalse("no cap means the 30 s floor, so nothing fires within 300 ms", fired.await(300, TimeUnit.MILLISECONDS))
        } finally {
            handle.close()
        }
    }

    @Test
    fun `closing before expiry never fires`() {
        val fired = CountDownLatch(1)
        val handle = DecodeDeadline.afterAudioWithin { 60_000L }.arm(0L) { fired.countDown() }
        handle.close()
        assertFalse("a disarmed deadline must not fire", fired.await(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `the provider is read when the deadline starts and once per arm`() {
        val reads = AtomicInteger(0)
        val fired = CountDownLatch(1)
        var readsAtExpiry = -1
        val handle = DecodeDeadline.afterAudioWithin {
            reads.incrementAndGet()
            7L
        }.arm(1_000L) {
            readsAtExpiry = reads.get()
            fired.countDown()
        }
        try {
            assertTrue("the 7 ms cap must fire within 2 s of real time", fired.await(2, TimeUnit.SECONDS))
            assertEquals("the provider is read once, by the deadline's own coroutine", 1, readsAtExpiry)
        } finally {
            handle.close()
        }
    }
}
