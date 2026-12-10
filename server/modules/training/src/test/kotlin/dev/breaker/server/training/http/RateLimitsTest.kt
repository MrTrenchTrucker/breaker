package dev.breaker.server.training.http

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class RateLimitsTest {
    /** A clock the test moves by hand. */
    private class HandClock(var ms: Long) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(ms)
    }

    @Test
    fun the_cap_holds_inside_the_window_and_a_new_window_opens_after_a_minute() {
        val clock = HandClock(1_000_000)
        val limits = RateLimits(clock) { 3 }
        repeat(3) { assertEquals(LimitAnswer.Allowed, limits.allow(Bucket.UPLOAD, 1)) }
        clock.ms += 59_001
        assertEquals("1 s left, rounded up", LimitAnswer.Refused(1), limits.allow(Bucket.UPLOAD, 1))
        clock.ms += 999
        assertEquals(LimitAnswer.Allowed, limits.allow(Bucket.UPLOAD, 1))
    }

    @Test
    fun a_refused_request_does_not_move_the_window() {
        val clock = HandClock(0)
        val limits = RateLimits(clock) { 1 }
        limits.allow(Bucket.READ, 7)
        clock.ms = 30_000
        assertEquals(LimitAnswer.Refused(30), limits.allow(Bucket.READ, 7))
        clock.ms = 60_000
        assertEquals(LimitAnswer.Allowed, limits.allow(Bucket.READ, 7))
    }

    @Test
    fun old_windows_are_dropped_so_the_map_does_not_grow() {
        val clock = HandClock(0)
        val limits = RateLimits(clock)
        for (account in 1L..100L) limits.allow(Bucket.START, account)
        clock.ms = 120_000
        limits.allow(Bucket.START, 1)
        assertEquals(1, limits.size())
    }

    @Test
    fun the_default_budgets_are_the_documented_ones() {
        assertEquals(listOf(60, 10, 120, 10), Bucket.entries.map { it.perMinute })
    }
}
