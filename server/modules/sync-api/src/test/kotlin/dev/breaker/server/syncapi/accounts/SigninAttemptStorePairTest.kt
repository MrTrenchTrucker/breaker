package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

internal class SigninAttemptStorePairTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var store: SigninAttemptStore

    private val start = Instant.ofEpochMilli(AccountFixtures.FIXED_MILLIS)
    private val addressA = "10.0.0.1"
    private val addressB = "10.0.0.2"

    @Before
    fun openStore() {
        temp = openTemp()
        store = SigninAttemptStore(temp.db, Clock.fixed(start, ZoneOffset.UTC))
    }

    @Test
    fun `a wrong try from address A never counts or locks the pair for address B`() {
        recordWrong("alice", addressA)
        assertNull("no pair row exists for address B", attemptOf("alice", addressB))
        assertEquals("pair B is not locked", 0L, lockedUntil("alice", addressB))
        assertEquals("the name row counts the try", 1L, attemptOf("alice")!!.wrongCount)
    }

    @Test
    fun `five wrong tries from address A lock A and not address B`() {
        repeat(5) { recordWrong("alice", addressA) }
        assertEquals(
            "pair A is locked for 15 minutes",
            start.toEpochMilli() + 15L * 60 * 1000,
            attemptOf("alice", addressA)!!.lockedUntilMs,
        )
        assertNull("pair B has no row", attemptOf("alice", addressB))
        assertEquals("pair B is not locked", 0L, lockedUntil("alice", addressB))
    }

    @Test
    fun `four wrong tries from each of five addresses lock the name though no pair is locked`() {
        val addresses = listOf("10.0.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4", "10.0.0.5")
        for (address in addresses) {
            repeat(4) { recordWrong("alice", address) }
        }
        assertEquals(
            "the name row is locked for 15 minutes",
            start.toEpochMilli() + 15L * 60 * 1000,
            attemptOf("alice")!!.lockedUntilMs,
        )
        for (address in addresses) {
            assertEquals("pair $address counts four", 4L, attemptOf("alice", address)!!.wrongCount)
            assertEquals("pair $address is not locked", 0L, attemptOf("alice", address)!!.lockedUntilMs)
        }
    }

    @Test
    fun `an unreadable address null blank or 65 characters makes no pair row and counts toward the name only`() {
        val unreadable: List<String?> = listOf(null, "", "   ", "a".repeat(65))
        for (address in unreadable) {
            recordWrong("alice", address)
        }
        assertEquals("the name row counts all four tries", 4L, attemptOf("alice")!!.wrongCount)
        assertEquals("no pair row was made", 0L, pairRowCount("alice"))
    }

    @Test
    fun `nineteen unreadable wrong tries do not lock and the twentieth locks the name`() {
        repeat(19) { recordWrong("alice", null) }
        assertEquals("19 tries: the name is not locked", 0L, lockedUntil("alice"))
        assertEquals("19 tries: the count is 19", 19L, attemptOf("alice")!!.wrongCount)
        recordWrong("alice", null)
        assertEquals(
            "the 20th try locks the name for 15 minutes",
            start.toEpochMilli() + 15L * 60 * 1000,
            lockedUntil("alice"),
        )
        assertEquals("no pair row was made", 0L, pairRowCount("alice"))
    }

    @Test
    fun `clearRight deletes the name row and that pair row and leaves another address pair row`() {
        recordWrong("alice", addressA)
        recordWrong("alice", addressB)
        runBlocking { store.clearRight("alice", addressA) }
        assertNull("the name row is deleted", attemptOf("alice"))
        assertNull("the pair row of address A is deleted", attemptOf("alice", addressA))
        assertEquals("the pair row of address B is left", 1L, attemptOf("alice", addressB)!!.wrongCount)
    }

    @Test
    fun `clear deletes every row of the name and leaves the rows of other names`() {
        recordWrong("alice", addressA)
        recordWrong("alice", addressB)
        recordWrong("alice", null)
        recordWrong("bob", addressA)
        runBlocking { store.clear("alice") }
        assertNull("the name row is deleted", attemptOf("alice"))
        assertEquals("no pair row of the name is left", 0L, pairRowCount("alice"))
        assertEquals("the pair row of bob is left", 1L, attemptOf("bob", addressA)!!.wrongCount)
    }

    @Test
    fun `a try on a locked pair changes nothing but still counts the name row`() {
        repeat(5) { recordWrong("alice", addressA) }
        val lockedBefore = attemptOf("alice", addressA)!!.lockedUntilMs
        val countBefore = attemptOf("alice", addressA)!!.wrongCount
        runBlocking { storeAt(60).recordWrong("alice", addressA) }
        assertEquals("pair A count unchanged while locked", countBefore, attemptOf("alice", addressA)!!.wrongCount)
        assertEquals("pair A lock unchanged while locked", lockedBefore, attemptOf("alice", addressA)!!.lockedUntilMs)
        assertEquals("the name row still counts the try", 6L, attemptOf("alice")!!.wrongCount)
    }

    @Test
    fun `the sweep keeps a row locked now and deletes an expired lock and a stale partial count at their edges`() {
        val now = start.toEpochMilli()
        insertRow("alice", "", 20L, now + 1L, now)
        insertRow("alice", addressA, 5L, now + 1L, now - 2_000L)
        insertRow("alice", addressB, 5L, now, now - 2_000L)
        insertRow("alice", "10.0.0.3", 3L, 0L, now - 900_001L)
        insertRow("alice", "10.0.0.4", 2L, 0L, now - 900_000L)
        assertEquals("two rows deleted", 2, runBlocking { store.deleteStale() })
        assertNotNull("the name row locked now is kept", attemptOf("alice"))
        assertNotNull("the pair row locked now is kept", attemptOf("alice", addressA))
        assertNull("the pair row whose lock ends exactly now is deleted", attemptOf("alice", addressB))
        assertNull("the pair row 15 minutes and 1 ms old is deleted", attemptOf("alice", "10.0.0.3"))
        assertNotNull("the pair row exactly 15 minutes old is kept", attemptOf("alice", "10.0.0.4"))
    }

    private fun storeAt(seconds: Long): SigninAttemptStore =
        SigninAttemptStore(temp.db, Clock.fixed(start.plusSeconds(seconds), ZoneOffset.UTC))

    private fun recordWrong(folded: String, addressKey: String?) {
        runBlocking { store.recordWrong(folded, addressKey) }
    }

    private fun attemptOf(folded: String, addressKey: String? = null): SigninAttemptStore.AttemptInfo? =
        runBlocking { store.attemptOf(folded, addressKey) }

    private fun lockedUntil(folded: String, addressKey: String? = null): Long =
        runBlocking { store.lockedUntil(folded, addressKey) }

    private fun pairRowCount(folded: String): Long =
        inTransaction(temp) { connection ->
            TestDatabases.longs(
                connection,
                "SELECT count(*) FROM signin_attempts WHERE username_lower = '$folded' AND address_key <> ''",
            ).single()
        }

    private fun insertRow(
        folded: String,
        addressKey: String,
        wrongCount: Long,
        lockedUntilMs: Long,
        lastAttemptMs: Long,
    ) {
        inTransaction(temp) { connection ->
            connection.prepareStatement(
                "INSERT INTO signin_attempts (username_lower, address_key, wrong_count, locked_until_ms, last_attempt_ms) VALUES (?, ?, ?, ?, ?)",
            ).use { statement ->
                statement.setString(1, folded)
                statement.setString(2, addressKey)
                statement.setLong(3, wrongCount)
                statement.setLong(4, lockedUntilMs)
                statement.setLong(5, lastAttemptMs)
                statement.executeUpdate()
            }
        }
    }
}
