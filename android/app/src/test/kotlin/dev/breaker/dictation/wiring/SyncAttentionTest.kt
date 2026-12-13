package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Tests for `SyncAttention`: record/snapshot with injected clock, latest value wins, running total, null before first record. */
class SyncAttentionTest {

    @Test
    fun `snapshot is null before any record`() {
        val attention = SyncAttention(clock = { 0L })
        assertNull("no record yet -> null snapshot", attention.snapshot())
    }

    @Test
    fun `total is zero before any record`() {
        val attention = SyncAttention(clock = { 0L })
        assertEquals("no record yet -> total 0", 0, attention.total())
    }

    @Test
    fun `record then snapshot returns the recorded value and time`() {
        val clock = ManualClock()
        val attention = SyncAttention(clock = { clock.nowMillis })
        attention.record(5)
        val snap = attention.snapshot()
        assertEquals("parked count recorded", 5, snap?.parkedCount)
        assertEquals("time recorded from clock", 0L, snap?.atMillis)
        assertEquals("total is the recorded value", 5, attention.total())
    }

    @Test
    fun `latest record wins for snapshot`() {
        val clock = ManualClock()
        val attention = SyncAttention(clock = { clock.nowMillis })
        attention.record(3)
        clock.advance(100)
        attention.record(7)
        val snap = attention.snapshot()
        assertEquals("latest parked count wins", 7, snap?.parkedCount)
        assertEquals("latest time wins", 100L, snap?.atMillis)
        assertEquals("total is sum of both records", 10, attention.total())
    }

    @Test
    fun `a zero or negative count is never recorded`() {
        val clock = ManualClock()
        val attention = SyncAttention(clock = { clock.nowMillis })
        attention.record(0)
        attention.record(-1)
        assertNull("nothing recorded for zero or negative", attention.snapshot())
        assertEquals("total unchanged", 0, attention.total())
        attention.record(2)
        attention.record(0)
        assertEquals("a later zero leaves the latest report", 2, attention.snapshot()?.parkedCount)
        assertEquals("and the sum", 2, attention.total())
    }

    @Test
    fun `multiple records keep only the latest for snapshot but total accumulates`() {
        val clock = ManualClock()
        val attention = SyncAttention(clock = { clock.nowMillis })
        attention.record(1)
        clock.advance(10)
        attention.record(2)
        clock.advance(10)
        attention.record(3)
        val snap = attention.snapshot()
        assertEquals("only latest kept for snapshot", 3, snap?.parkedCount)
        assertEquals("time of latest", 20L, snap?.atMillis)
        assertEquals("total accumulates all positive records", 6, attention.total())
    }

    @Test
    fun `record zero between positives does not add to total`() {
        val clock = ManualClock()
        val attention = SyncAttention(clock = { clock.nowMillis })
        attention.record(2)
        clock.advance(10)
        attention.record(0)
        clock.advance(10)
        attention.record(3)
        val snap = attention.snapshot()
        assertEquals("latest parked count is 3", 3, snap?.parkedCount)
        assertEquals("total is 2 + 3 = 5", 5, attention.total())
    }
}
