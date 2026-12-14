package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// A clock that steps back: a window that starts after the clock's now counts as expired, and the next request opens it anew.
internal class RateLimitClockStepTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase

    @Before
    fun openDb() {
        temp = openTemp()
    }

    private fun storeAt(millis: Long): RateLimitCounterStore =
        RateLimitCounterStore(temp.db, Clock.fixed(Instant.ofEpochMilli(millis), ZoneOffset.UTC))

    @Test
    fun `a window that started in the future is expired and the first request is allowed`() = runBlocking {
        val later = storeAt(100_000)
        assertEquals("sync-api: first request at 100000", RateLimitResult.Allowed, later.check("r", "a", 2))
        assertEquals("sync-api: second request at 100000", RateLimitResult.Allowed, later.check("r", "a", 2))
        val stepped = storeAt(40_000)
        assertEquals("sync-api: first request after the step back", RateLimitResult.Allowed, stepped.check("r", "a", 2))
    }

    @Test
    fun `after a step back the new window counts again from one`() = runBlocking {
        val later = storeAt(100_000)
        later.check("r", "a", 2)
        later.check("r", "a", 2)
        val stepped = storeAt(40_000)
        assertEquals("sync-api: first request in the new window", RateLimitResult.Allowed, stepped.check("r", "a", 2))
        assertEquals("sync-api: second request in the new window", RateLimitResult.Allowed, stepped.check("r", "a", 2))
        val third = stepped.check("r", "a", 2)
        assertTrue("sync-api: third request in the new window is refused: $third", third is RateLimitResult.Refused)
        val refused = third as RateLimitResult.Refused
        assertTrue("sync-api: retry-after is at most one window: ${refused.retryAfterSeconds}", refused.retryAfterSeconds <= 60)
    }
}
