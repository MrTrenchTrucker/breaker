package dev.breaker.server.syncapi.reset

import dev.breaker.server.syncapi.accounts.UpdateRoleResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The world has bob as the only admin. promoteAlice makes a second admin, so the two can be reset in turn.
internal class ResetStoreLastAdminTest : ResetStoreTestBase() {

    private fun promoteAlice() {
        val result = runBlocking { accounts.setAdminRole("alice", true) }
        assertTrue("sync-api: alice is promoted, got $result", result is UpdateRoleResult.Updated)
    }

    private fun guarded(name: String): ResetAccountResult = runBlocking { store.resetAccount(name, keepAnAdmin = true) }

    private fun usableAdmins(): Long = num("SELECT count(*) FROM accounts WHERE role = 'admin' AND reset_pending = 0")

    @Test
    fun `a guarded reset of the second admin after the first one answers LastAdmin and changes nothing`() {
        promoteAlice()
        assertTrue("sync-api: the first reset of bob", guarded("bob") is ResetAccountResult.Reset)
        val before = worldState()
        assertEquals("sync-api: the second reset of alice", ResetAccountResult.LastAdmin, guarded("alice"))
        assertEquals("sync-api: a refused reset changed a table", before, worldState())
        assertEquals("sync-api: alice keeps the admin role", "admin", cell("SELECT role FROM accounts WHERE id = $alice"))
        assertEquals("sync-api: alice is not pending", "0", col("reset_pending", alice))
    }

    // The database is held while both resets queue their first transaction, so a check that ran in a
    // transaction of its own would see two usable admins for both of them.
    @Test
    fun `two guarded resets queued together give one Reset and one LastAdmin`() {
        promoteAlice()
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val results = runBlocking {
            withTimeout(20_000L) {
                launch(Dispatchers.Default) {
                    temp.db.transaction { _ ->
                        held.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
                try {
                    assertTrue("sync-api: the database is not held", held.await(10, TimeUnit.SECONDS))
                    val first = async { store.resetAccount("bob", keepAnAdmin = true) }
                    val second = async { store.resetAccount("alice", keepAnAdmin = true) }
                    yield()
                    release.countDown()
                    listOf(first.await(), second.await())
                } finally {
                    release.countDown()
                }
            }
        }
        assertEquals("sync-api: results that answered Reset", 1, results.count { it is ResetAccountResult.Reset })
        assertEquals("sync-api: results that answered LastAdmin", 1, results.count { it == ResetAccountResult.LastAdmin })
        assertEquals("sync-api: usable admins left", 1L, usableAdmins())
    }

    @Test
    fun `a guarded reset of an admin waiting for a reset is allowed while a usable admin remains`() {
        promoteAlice()
        assertTrue("sync-api: the first reset of bob", guarded("bob") is ResetAccountResult.Reset)
        assertEquals("sync-api: bob is pending", "1", col("reset_pending", bob))
        assertTrue("sync-api: the second reset of the pending bob", guarded("bob") is ResetAccountResult.Reset)
        assertEquals("sync-api: usable admins", 1L, usableAdmins())
    }

    @Test
    fun `a guarded reset of a plain user works when it is the only admin left`() {
        assertTrue("sync-api: guarded reset of a user", guarded("alice") is ResetAccountResult.Reset)
        assertEquals("sync-api: alice is pending", "1", col("reset_pending", alice))
        assertEquals("sync-api: bob keeps the admin role", "admin", cell("SELECT role FROM accounts WHERE id = $bob"))
    }

    @Test
    fun `a guarded reset of the last usable admin answers LastAdmin and writes no code and no token`() {
        val before = worldState()
        val changeSeqBefore = col("change_seq", bob)
        assertEquals("sync-api: result of the last admin", ResetAccountResult.LastAdmin, guarded("bob"))
        assertEquals("sync-api: a table changed", before, worldState())
        assertEquals("sync-api: a code row exists after a refused reset", 0L, num("SELECT count(*) FROM reset_codes"))
        assertTrue("sync-api: the session of bob is live", isLive(bobSession))
        assertEquals("sync-api: change_seq of bob", changeSeqBefore, col("change_seq", bob))
    }

    @Test
    fun `demoting the only usable admin answers LastAdmin while the other admin waits for a reset`() {
        promoteAlice()
        assertTrue("sync-api: reset of bob", runBlocking { store.resetAccount("bob") } is ResetAccountResult.Reset)
        val result = runBlocking { accounts.setAdminRole("alice", false) }
        assertTrue("sync-api: the last usable admin demoted, got $result", result is UpdateRoleResult.LastAdmin)
        assertEquals("sync-api: alice keeps the admin role", "admin", cell("SELECT role FROM accounts WHERE id = $alice"))
    }
}
