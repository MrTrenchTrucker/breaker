package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Tests for the full-table rule of [RateLimitCounterStore]: what is dropped, what is evicted, and what is never touched. */
internal class RateLimitFullTableTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase

    @Before
    fun openDb() {
        temp = openTemp()
    }

    // ---------- helpers ----------

    // Stores over the one temp database, each with its own fixed clock and row cap.
    private fun storeAt(millis: Long, maxRows: Int): RateLimitCounterStore =
        RateLimitCounterStore(temp.db, Clock.fixed(Instant.ofEpochMilli(millis), ZoneOffset.UTC), maxRows = maxRows)

    private suspend fun rowCount(): Long =
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count(*) FROM rate_limit_counters").use { statement ->
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }

    // The count of one row, or -1 when the row does not exist.
    private suspend fun countOf(route: String, address: String): Long =
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement(
                "SELECT count FROM rate_limit_counters WHERE route = ? AND address = ?",
            ).use { statement ->
                statement.setString(1, route)
                statement.setString(2, address)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else -1L }
            }
        }

    // ---------- expired rows are dropped first ----------

    @Test
    fun `a table full of expired rows counts the new key and drops only the expired rows`() = runBlocking {
        storeAt(0, maxRows = 4).check("r", "k1", 10)
        storeAt(0, maxRows = 4).check("r", "k2", 10)
        storeAt(0, maxRows = 4).check("r", "k3", 10)
        storeAt(50_000, maxRows = 4).check("r", "k4", 10)
        assertEquals("a new key on a full table is counted", RateLimitResult.Allowed, storeAt(70_000, maxRows = 4).check("r", "n", 10))
        assertEquals("the new key has count 1", 1L, countOf("r", "n"))
        assertEquals("k1 expired and is dropped", -1L, countOf("r", "k1"))
        assertEquals("k2 expired and is dropped", -1L, countOf("r", "k2"))
        assertEquals("k3 expired and is dropped", -1L, countOf("r", "k3"))
        assertEquals("k4 is live and keeps its count", 1L, countOf("r", "k4"))
        assertEquals("the table holds the two rows that are left", 2L, rowCount())
    }

    // ---------- a live full table evicts exactly one row ----------

    @Test
    fun `a full live table evicts exactly the one oldest row and stays at the cap`() = runBlocking {
        storeAt(0, maxRows = 3).check("r", "a", 10)
        storeAt(1_000, maxRows = 3).check("r", "b", 10)
        storeAt(2_000, maxRows = 3).check("r", "c", 10)
        assertEquals("the new key is counted", RateLimitResult.Allowed, storeAt(3_000, maxRows = 3).check("r", "d", 10))
        assertEquals("the oldest row is gone", -1L, countOf("r", "a"))
        assertEquals("b stays with its count", 1L, countOf("r", "b"))
        assertEquals("c stays with its count", 1L, countOf("r", "c"))
        assertEquals("d is counted", 1L, countOf("r", "d"))
        assertEquals("the table stays at the cap", 3L, rowCount())
    }

    // ---------- the global row is never evicted ----------

    @Test
    fun `a global row is never evicted even when it is the oldest`() = runBlocking {
        storeAt(0, maxRows = 3).check("r", RateLimitCounterStore.GLOBAL_ADDRESS, 120)
        storeAt(1_000, maxRows = 3).check("r", "p", 10)
        storeAt(2_000, maxRows = 3).check("r", "q", 10)
        assertEquals("the new key is counted", RateLimitResult.Allowed, storeAt(3_000, maxRows = 3).check("r", "s", 10))
        assertEquals("the global row survives", 1L, countOf("r", RateLimitCounterStore.GLOBAL_ADDRESS))
        assertEquals("the oldest non-global row is gone", -1L, countOf("r", "p"))
        assertEquals("q stays with its count", 1L, countOf("r", "q"))
        assertEquals("s is counted", 1L, countOf("r", "s"))
        assertEquals("the table stays at the cap", 3L, rowCount())
    }

    @Test
    fun `an expired global row is not dropped when the table is full`() = runBlocking {
        storeAt(0, maxRows = 3).check("r", RateLimitCounterStore.GLOBAL_ADDRESS, 120)
        storeAt(0, maxRows = 3).check("r", "p", 10)
        storeAt(0, maxRows = 3).check("r", "q", 10)
        assertEquals("the new key is counted", RateLimitResult.Allowed, storeAt(100_000, maxRows = 3).check("r", "n", 10))
        assertEquals("the expired global row is kept", 1L, countOf("r", RateLimitCounterStore.GLOBAL_ADDRESS))
        assertEquals("expired p is dropped", -1L, countOf("r", "p"))
        assertEquals("expired q is dropped", -1L, countOf("r", "q"))
        assertEquals("n is counted", 1L, countOf("r", "n"))
        assertEquals("the table holds the two rows that are left", 2L, rowCount())
    }

    // ---------- ties on the window start go by route, then address ----------

    @Test
    fun `two oldest rows with the same window start are broken by route then address`() = runBlocking {
        storeAt(0, maxRows = 3).check("register", "z", 10)
        storeAt(0, maxRows = 3).check("salt", "a", 10)
        storeAt(0, maxRows = 3).check("salt", "b", 10)
        assertEquals("the first new key is counted", RateLimitResult.Allowed, storeAt(0, maxRows = 3).check("salt", "n", 10))
        assertEquals("the lowest route goes first", -1L, countOf("register", "z"))
        assertEquals("salt a stays", 1L, countOf("salt", "a"))
        assertEquals("salt b stays", 1L, countOf("salt", "b"))
        assertEquals("salt n is counted", 1L, countOf("salt", "n"))
        assertEquals("the second new key is counted", RateLimitResult.Allowed, storeAt(0, maxRows = 3).check("salt", "m", 10))
        assertEquals("the lowest address of the same route goes next", -1L, countOf("salt", "a"))
        assertEquals("salt b still has its count", 1L, countOf("salt", "b"))
        assertEquals("salt n still has its count", 1L, countOf("salt", "n"))
        assertEquals("salt m is counted", 1L, countOf("salt", "m"))
        assertEquals("the table stays at the cap", 3L, rowCount())
    }

    // ---------- a row that starts after the clock reading is not live ----------

    @Test
    fun `a row that started after the clock reading is dropped as not live`() = runBlocking {
        storeAt(100_000, maxRows = 3).check("r", "f1", 10)
        storeAt(100_500, maxRows = 3).check("r", "f2", 10)
        storeAt(100_500, maxRows = 3).check("r", "f3", 10)
        assertEquals("the new key is counted", RateLimitResult.Allowed, storeAt(40_000, maxRows = 3).check("r", "n", 10))
        assertEquals("f1 is not live and is dropped", -1L, countOf("r", "f1"))
        assertEquals("f2 is not live and is dropped", -1L, countOf("r", "f2"))
        assertEquals("f3 is not live and is dropped", -1L, countOf("r", "f3"))
        assertEquals("n is counted", 1L, countOf("r", "n"))
        assertEquals("only the new key is left", 1L, rowCount())
    }

    // ---------- a table of global rows only ----------

    @Test
    fun `a table holding only global rows answers a new key uncounted`() = runBlocking {
        storeAt(0, maxRows = 2).check("a", RateLimitCounterStore.GLOBAL_ADDRESS, 120)
        storeAt(0, maxRows = 2).check("b", RateLimitCounterStore.GLOBAL_ADDRESS, 120)
        assertEquals("the table is full of global rows", 2L, rowCount())
        assertEquals("a new key is answered Allowed", RateLimitResult.Allowed, storeAt(0, maxRows = 2).check("c", "k", 10))
        assertEquals("the new key has no row", -1L, countOf("c", "k"))
        assertEquals("the table did not change", 2L, rowCount())
        assertEquals("the first global row is unchanged", 1L, countOf("a", RateLimitCounterStore.GLOBAL_ADDRESS))
    }

    // ---------- a full table never refuses ----------

    @Test
    fun `a full table never refuses a new key`() = runBlocking {
        for (i in 1..3) { storeAt(0, maxRows = 3).check("r", "l$i", 10) }
        for (i in 0..9) {
            assertEquals("new key n$i is Allowed", RateLimitResult.Allowed, storeAt(3_000, maxRows = 3).check("r", "n$i", 10))
        }
        assertEquals("the table stays at 3 rows", 3L, rowCount())
        assertEquals("n7 is counted", 1L, countOf("r", "n7"))
        assertEquals("n8 is counted", 1L, countOf("r", "n8"))
        assertEquals("n9 is counted", 1L, countOf("r", "n9"))
    }
}
