package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

private const val ADDR = "10.0.0.1"

internal class AccountStoreLockedTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var store: AccountStore

    private val start = Instant.ofEpochMilli(AccountFixtures.FIXED_MILLIS)

    @Before
    fun openStore() {
        temp = openTemp()
        store = AccountFixtures.newStore(
            temp,
            VerifierHasher(iterations = AccountFixtures.FAST_ITERATIONS),
            Clock.fixed(start, ZoneOffset.UTC),
        )
    }

    private fun register(name: String, seed: Int) =
        AccountFixtures.registered(runBlocking { store.register(name, AccountFixtures.salt(seed), AccountFixtures.validKdf, 1, AccountFixtures.verifier(seed)) })

    private fun attemptOf(foldedName: String) =
        runBlocking { store.attempts.attemptOf(foldedName, ADDR) }

    private fun rowsOf(foldedName: String): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count(*) FROM signin_attempts WHERE username_lower = ?").use { statement ->
                statement.setString(1, foldedName)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }
    }

    @Test
    fun `fifth wrong try is plain Rejected and sets the lock`() {
        register("alice", 1)
        repeat(4) { runBlocking { store.verify("alice", AccountFixtures.verifier(2), ADDR) } }
        val fifth = runBlocking { store.verify("alice", AccountFixtures.verifier(2), ADDR) }
        assertEquals("fifth wrong is Rejected", VerifyResult.Rejected, fifth)
        assertEquals("count is 5", 5L, attemptOf("alice")!!.wrongCount)
        assertTrue("alice is locked", attemptOf("alice")!!.lockedUntilMs > start.toEpochMilli())
    }

    @Test
    fun `sixth wrong try inside the wait returns Locked and touches nothing`() {
        register("alice", 1)
        repeat(5) { runBlocking { store.verify("alice", AccountFixtures.verifier(2), ADDR) } }
        val lockedBefore = attemptOf("alice")!!.lockedUntilMs
        val countBefore = attemptOf("alice")!!.wrongCount
        val sixth = runBlocking { store.verify("alice", AccountFixtures.verifier(2), ADDR) }
        assertTrue("sixth wrong inside wait is Locked", sixth is VerifyResult.Locked)
        assertEquals("count untouched inside wait", countBefore, attemptOf("alice")!!.wrongCount)
        assertEquals("locked_until untouched inside wait", lockedBefore, attemptOf("alice")!!.lockedUntilMs)
    }

    @Test
    fun `right password inside the wait returns Locked and touches nothing`() {
        register("alice", 1)
        repeat(5) { runBlocking { store.verify("alice", AccountFixtures.verifier(2), ADDR) } }
        val lockedBefore = attemptOf("alice")!!.lockedUntilMs
        val result = runBlocking { store.verify("alice", AccountFixtures.verifier(1), ADDR) }
        assertTrue("right password inside wait is Locked", result is VerifyResult.Locked)
        assertEquals("count untouched after right password inside wait", 5L, attemptOf("alice")!!.wrongCount)
        assertEquals("locked_until untouched after right password inside wait", lockedBefore, attemptOf("alice")!!.lockedUntilMs)
    }

    @Test
    fun `right password after the lock expires returns Verified and clears the row`() {
        register("alice", 1)
        repeat(5) { runBlocking { store.verify("alice", AccountFixtures.verifier(2), ADDR) } }
        assertTrue("alice is locked", attemptOf("alice")!!.lockedUntilMs > start.toEpochMilli())
        val clock = mutableClock(start.plusSeconds(16 * 60L))
        val store2 = AccountFixtures.newStore(temp, VerifierHasher(iterations = AccountFixtures.FAST_ITERATIONS), clock)
        val result = runBlocking { store2.verify("alice", AccountFixtures.verifier(1), ADDR) }
        assertTrue("right password after expiry returns Verified", result is VerifyResult.Verified)
        assertEquals("every row of alice is cleared after success", 0L, rowsOf("alice"))
    }

    @Test
    fun `verify fail-open on DROP TABLE wrong verifier returns Rejected nothing throws`() {
        register("alice", 1)
        runBlocking {
            temp.db.transaction { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate("DROP TABLE signin_attempts")
                }
            }
        }
        val wrong = runBlocking { store.verify("alice", AccountFixtures.verifier(2)) }
        assertEquals("wrong verifier after DROP TABLE is Rejected", VerifyResult.Rejected, wrong)
        val right = runBlocking { store.verify("alice", AccountFixtures.verifier(1)) }
        assertTrue("right verifier after DROP TABLE is Verified", right is VerifyResult.Verified)
        val malformed = runBlocking { store.verify("a b", AccountFixtures.verifier(1)) }
        assertEquals("malformed after DROP TABLE is Rejected", VerifyResult.Rejected, malformed)
        val unknown = runBlocking { store.verify("nobody", AccountFixtures.verifier(1)) }
        assertEquals("an unknown name after DROP TABLE is Rejected", VerifyResult.Rejected, unknown)
    }

    @Test
    fun `an unknown name locked by five wrong tries returns Locked`() {
        runBlocking { store.verify("nobody", AccountFixtures.verifier(1), ADDR) }
        repeat(3) { runBlocking { store.verify("nobody", AccountFixtures.verifier(2), ADDR) } }
        val fifth = runBlocking { store.verify("nobody", AccountFixtures.verifier(2), ADDR) }
        assertEquals("fifth wrong for unknown name is Rejected", VerifyResult.Rejected, fifth)
        val sixth = runBlocking { store.verify("nobody", AccountFixtures.verifier(1), ADDR) }
        assertTrue("sixth wrong for unknown name inside wait is Locked", sixth is VerifyResult.Locked)
    }

    private fun mutableClock(instant: Instant): Clock =
        object : Clock() {
            override fun getZone(): java.time.ZoneId = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId): Clock = this
            override fun instant(): java.time.Instant = instant
        }
}
