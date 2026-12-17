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

private const val ADDR_A = "10.0.0.1"
private const val ADDR_B = "10.0.0.2"

internal class AccountStoreAddressLockTest : TempDatabaseTest() {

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
        runBlocking { store.settings.setWrongPwLimitEnabled(true) }
        AccountFixtures.registered(
            runBlocking {
                store.register("alice", AccountFixtures.salt(1), AccountFixtures.validKdf, 1, AccountFixtures.verifier(1))
            },
        )
    }

    private fun verify(address: String?, seed: Int): VerifyResult =
        runBlocking { store.verify("alice", AccountFixtures.verifier(seed), address) }

    private fun wrong(address: String?, times: Int): List<VerifyResult> =
        (1..times).map { verify(address, 2) }

    private fun attempt(address: String?): SigninAttemptStore.AttemptInfo? =
        runBlocking { store.attempts.attemptOf("alice", address) }

    // Rows of alice with this address key; the name row has the key "", and a null key counts every row.
    private fun rowsFor(addressKey: String?): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            val filter = if (addressKey == null) "" else " AND address_key = ?"
            connection.prepareStatement("SELECT count(*) FROM signin_attempts WHERE username_lower = ?$filter").use { statement ->
                statement.setString(1, "alice")
                if (addressKey != null) statement.setString(2, addressKey)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }
    }

    @Test
    fun `five wrong tries from one address lock that address and its right password is Locked`() {
        assertEquals("the five tries from A are Rejected", List(5) { VerifyResult.Rejected }, wrong(ADDR_A, 5))
        assertEquals("the pair row of A holds five", 5L, attempt(ADDR_A)!!.wrongCount)
        assertEquals("the right password from A is Locked", VerifyResult.Locked, verify(ADDR_A, 1))
    }

    @Test
    fun `a right password from another address verifies, clears the name row and its own pair row, and keeps the locked pair row`() {
        wrong(ADDR_A, 5)
        wrong(ADDR_B, 2)
        assertTrue("the right password from B verifies", verify(ADDR_B, 1) is VerifyResult.Verified)
        assertEquals("the name row is cleared", 0L, rowsFor(""))
        assertEquals("the pair row of B is cleared", 0L, rowsFor(ADDR_B))
        assertEquals("the pair row of A is kept", 1L, rowsFor(ADDR_A))
        assertTrue("A stays locked", attempt(ADDR_A)!!.lockedUntilMs > start.toEpochMilli())
        assertEquals("the right password from A is still Locked", VerifyResult.Locked, verify(ADDR_A, 1))
    }

    @Test
    fun `twenty wrong tries from twenty addresses lock the name and a right password from a new address is Locked`() {
        for (n in 1..20) {
            assertEquals("wrong try $n from its own address is Rejected", VerifyResult.Rejected, verify("10.0.1.$n", 2))
        }
        assertEquals("the name row holds twenty", 20L, attempt(null)!!.wrongCount)
        assertTrue("the name is locked by the twentieth try", attempt(null)!!.lockedUntilMs > start.toEpochMilli())
        assertEquals("a right password from a new address is Locked", VerifyResult.Locked, verify("10.0.1.99", 1))
    }

    @Test
    fun `with no address nothing locks before the twentieth wrong try and the twentieth locks the name`() {
        assertEquals("tries one to nineteen are Rejected", List(19) { VerifyResult.Rejected }, wrong(null, 19))
        assertEquals("the name row holds nineteen", 19L, attempt(null)!!.wrongCount)
        assertEquals("nothing is locked at nineteen", 0L, attempt(null)!!.lockedUntilMs)
        assertEquals("the twentieth wrong try is Rejected", VerifyResult.Rejected, verify(null, 2))
        assertTrue("the twentieth locks the name", attempt(null)!!.lockedUntilMs > start.toEpochMilli())
        assertEquals("a right password with no address is Locked", VerifyResult.Locked, verify(null, 1))
        assertEquals("only the name row exists, no pair row is made", 1L, rowsFor(null))
    }

    @Test
    fun `with the admin switch off nothing is counted and nothing is refused`() {
        runBlocking { store.settings.setWrongPwLimitEnabled(false) }
        assertEquals("every wrong try is Rejected, never Locked", List(21) { VerifyResult.Rejected }, wrong(ADDR_A, 21))
        assertTrue("the right password from A verifies", verify(ADDR_A, 1) is VerifyResult.Verified)
        assertEquals("no row is written", 0L, rowsFor(null))
    }

    @Test
    fun `with the admin switch off the existing rows are kept and a locked address still verifies`() {
        wrong(ADDR_A, 5)
        val before = attempt(ADDR_A)
        assertTrue("setup: A is locked", before!!.lockedUntilMs > start.toEpochMilli())
        runBlocking { store.settings.setWrongPwLimitEnabled(false) }
        assertTrue("the right password from A verifies with the switch off", verify(ADDR_A, 1) is VerifyResult.Verified)
        assertEquals("the pair row of A is kept as it was", before, attempt(ADDR_A))
        assertEquals("the name row is kept as it was", 5L, attempt(null)!!.wrongCount)
        assertEquals("both rows are kept", 2L, rowsFor(null))
    }
}
