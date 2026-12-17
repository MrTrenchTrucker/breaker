package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.auth.LOGIN_GLOBAL
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

internal class SigninAttemptCapReachabilityTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase

    private val base: Instant = Instant.ofEpochMilli(1_700_000_000_000L)

    @Before
    fun openDatabase() {
        temp = openTemp()
    }

    @Test
    fun `the locks the login limit lets in stay below the default row cap`() {
        val lockWaitMs = SigninAttemptStore.LOCK_WAIT_MS
        val windowMs = RateLimitCounterStore.WINDOW_MS
        val windows = lockWaitMs / windowMs + 1
        val loginGlobal = LOGIN_GLOBAL.toLong()
        val pairLimit = SigninAttemptStore.PAIR_LIMIT
        val nameLimit = SigninAttemptStore.NAME_LIMIT
        val pairRows = windows * loginGlobal / pairLimit
        val nameRows = windows * loginGlobal / nameLimit
        val bound = pairRows + nameRows
        val numbers = "lockWaitMs=$lockWaitMs windowMs=$windowMs windows=$windows loginGlobal=$loginGlobal " +
            "pairLimit=$pairLimit nameLimit=$nameLimit pairRows=$pairRows nameRows=$nameRows bound=$bound " +
            "defaultMaxRows=${SigninAttemptStore.DEFAULT_MAX_ROWS}"
        assertEquals("windows overlapping one wait period: $numbers", 16L, windows)
        assertEquals("proof that locked rows can never reach the cap, bound from the login limit: $numbers", 960L, bound)
        assertTrue(
            "proof that locked rows can never reach the cap, bound is strictly below the default row cap: $numbers",
            bound < SigninAttemptStore.DEFAULT_MAX_ROWS.toLong(),
        )

        // A lock's tries may start up to one wait period apart, so they can begin before the span above.
        val chainPairWindows = pairLimit * lockWaitMs / windowMs + 1
        val chainNameWindows = nameLimit * lockWaitMs / windowMs + 1
        val chainBound = chainPairWindows * loginGlobal / pairLimit + chainNameWindows * loginGlobal / nameLimit
        val chainNumbers = "chainPairWindows=$chainPairWindows chainNameWindows=$chainNameWindows " +
            "chainBound=$chainBound $numbers"
        assertEquals("proof that locked rows can never reach the cap, chain bound: $chainNumbers", 7260L, chainBound)
        assertTrue(
            "proof that locked rows can never reach the cap, chain bound is strictly below the default row cap: $chainNumbers",
            chainBound < SigninAttemptStore.DEFAULT_MAX_ROWS.toLong(),
        )
    }

    @Test
    fun `a new name with an address at the cap is counted and the oldest unlocked rows go`() {
        val clock = FixedClock(base)
        val store = newStore(clock)
        for (index in 1..4) {
            clock.at = base.plusSeconds(index.toLong())
            tries(store, "a$index", 1)
        }
        assertEquals("four unlocked rows fill the cap", 4L, rowCount())
        clock.at = base.plusSeconds(10)
        tries(store, "n5", 1, "10.0.0.5")
        assertEquals("the new name has its name row", 1L, wrongCountOf("n5"))
        assertEquals("the new name has its pair row", 1L, wrongCountOf("n5", "10.0.0.5"))
        assertNull("a1, the oldest unlocked row, is evicted", wrongCountOf("a1"))
        assertNull("a2 is evicted by the pair row of the same try", wrongCountOf("a2"))
        assertEquals("a3 is kept", 1L, wrongCountOf("a3"))
        assertEquals("a4 is kept", 1L, wrongCountOf("a4"))
        assertEquals("the row count stays at the cap", 4L, rowCount())
    }

    @Test
    fun `four locked rows leave a new key uncounted with no throw and the cap unchanged`() {
        val clock = FixedClock(base)
        val store = newStore(clock)
        for (name in listOf("l1", "l2", "l3", "l4")) {
            lockName(store, name)
        }
        assertEquals("four locked rows fill the cap", 4L, rowCount())
        clock.at = base.plusSeconds(1)
        tries(store, "n5", 1, "10.0.0.5")
        assertEquals("the row count stays at the cap", 4L, rowCount())
        assertNull("nothing is counted for the new name", wrongCountOf("n5"))
        assertNull("nothing is counted for the new pair", wrongCountOf("n5", "10.0.0.5"))
        for (name in listOf("l1", "l2", "l3", "l4")) {
            assertEquals("$name keeps its NAME_LIMIT tries", SigninAttemptStore.NAME_LIMIT, wrongCountOf(name))
        }
    }

    @Test
    fun `three locked rows and one unlocked row, a new name evicts the unlocked row and keeps the locks`() {
        val clock = FixedClock(base)
        val store = newStore(clock)
        for (name in listOf("l1", "l2", "l3")) {
            lockName(store, name)
        }
        clock.at = base.plusSeconds(1)
        tries(store, "u1", 1)
        assertEquals("four rows fill the cap", 4L, rowCount())
        clock.at = base.plusSeconds(2)
        tries(store, "n9", 1)
        assertNull("u1, the only unlocked row, is evicted", wrongCountOf("u1"))
        assertEquals("the new name has its row", 1L, wrongCountOf("n9"))
        for (name in listOf("l1", "l2", "l3")) {
            assertEquals("$name keeps its NAME_LIMIT tries", SigninAttemptStore.NAME_LIMIT, wrongCountOf(name))
        }
        assertEquals("the row count stays at the cap", 4L, rowCount())
    }

    @Test
    fun `a first wrong try with an address on three locks makes the name row and skips the pair row`() {
        val clock = FixedClock(base)
        val store = newStore(clock)
        for (name in listOf("l1", "l2", "l3")) {
            lockName(store, name)
        }
        assertEquals("three locked rows", 3L, rowCount())
        clock.at = base.plusSeconds(1)
        tries(store, "n9", 1, "10.0.0.9")
        assertEquals("the row count is at the cap", 4L, rowCount())
        assertEquals("the name row of the try is made and stays", 1L, wrongCountOf("n9"))
        assertNull("the pair row is skipped: no other-name row is unlocked", wrongCountOf("n9", "10.0.0.9"))
        for (name in listOf("l1", "l2", "l3")) {
            assertEquals("$name keeps its NAME_LIMIT tries", SigninAttemptStore.NAME_LIMIT, wrongCountOf(name))
        }
    }

    @Test
    fun `a wrong try for an existing key is counted even when the table is full`() {
        val clock = FixedClock(base)
        val store = newStore(clock)
        for (index in 1..3) {
            clock.at = base.plusSeconds(index.toLong())
            tries(store, "a$index", 1)
        }
        clock.at = base.plusSeconds(4)
        tries(store, "a4", 1, "10.0.0.4")
        assertEquals("the table is full", 4L, rowCount())
        assertNull("a1, the oldest unlocked row, is evicted by the pair row of a4", wrongCountOf("a1"))
        clock.at = base.plusSeconds(10)
        tries(store, "a4", 1, "10.0.0.4")
        assertEquals("the a4 name row is counted again", 2L, wrongCountOf("a4"))
        assertEquals("the a4 pair row is counted again", 2L, wrongCountOf("a4", "10.0.0.4"))
        assertEquals("the row count stays at the cap", 4L, rowCount())
    }

    @Test
    fun `a first try with an address evicts the other-name unlocked row, makes the name row and skips the pair row`() {
        val clock = FixedClock(base)
        val store = newStore(clock)
        for (name in listOf("l1", "l2", "l3")) {
            lockName(store, name)
        }
        clock.at = base.plusSeconds(1)
        tries(store, "u1", 1)
        assertEquals("four rows fill the cap", 4L, rowCount())
        clock.at = base.plusSeconds(2)
        tries(store, "n9", 1, "10.0.0.9")
        assertNull("u1, the only other-name unlocked row, is evicted", wrongCountOf("u1"))
        assertEquals("the name row of the try is made and stays", 1L, wrongCountOf("n9"))
        assertNull("the pair row is skipped: no other-name row is unlocked", wrongCountOf("n9", "10.0.0.9"))
        for (name in listOf("l1", "l2", "l3")) {
            assertEquals("$name keeps its NAME_LIMIT tries", SigninAttemptStore.NAME_LIMIT, wrongCountOf(name))
        }
        assertEquals("the row count stays at the cap", 4L, rowCount())
    }

    private fun newStore(clock: Clock): SigninAttemptStore = SigninAttemptStore(temp.db, clock, maxRows = 4)

    // A name row with no address locks at NAME_LIMIT wrong tries: this makes one locked name row.
    private fun lockName(store: SigninAttemptStore, name: String) {
        tries(store, name, SigninAttemptStore.NAME_LIMIT.toInt())
    }

    private fun tries(store: SigninAttemptStore, name: String, times: Int, address: String? = null) {
        runBlocking { repeat(times) { store.recordWrong(name, address) } }
    }

    private fun rowCount(): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count(*) FROM signin_attempts").use { statement ->
                statement.executeQuery().use { rows ->
                    rows.next()
                    rows.getLong(1)
                }
            }
        }
    }

    private fun wrongCountOf(name: String, addressKey: String = SigninAttemptStore.NAME_KEY): Long? = runBlocking {
        temp.db.transaction<Long?> { connection ->
            connection.prepareStatement(
                "SELECT wrong_count FROM signin_attempts WHERE username_lower = ? AND address_key = ?",
            ).use { statement ->
                statement.setString(1, name)
                statement.setString(2, addressKey)
                statement.executeQuery().use { rows ->
                    if (rows.next()) rows.getLong(1) else null
                }
            }
        }
    }

    private class FixedClock(var at: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = at
    }
}
