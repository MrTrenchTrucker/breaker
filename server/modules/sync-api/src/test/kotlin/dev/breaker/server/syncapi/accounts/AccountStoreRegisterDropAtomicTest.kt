package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.auth.runSql
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import java.sql.SQLException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The drop of the wrong-password row and the insert of the account are ONE transaction: when the drop
 * fails, the account is not created and the row stays as it was. A drop run in a transaction of its own
 * after the insert would leave the account behind, still locked; these tests fail on that.
 */
internal class AccountStoreRegisterDropAtomicTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var store: AccountStore

    private val dropTrigger =
        "CREATE TRIGGER forced_drop_failure BEFORE DELETE ON signin_attempts " +
            "BEGIN SELECT RAISE(ABORT, 'forced'); END"

    @Before
    fun setUp() {
        temp = openTemp()
        store = AccountFixtures.newStore(temp)
    }

    // The verifier of seed 99 is never the one an account is registered with in these tests.
    private fun wrongTries(name: String, count: Int) {
        repeat(count) { runBlocking { store.verify(name, AccountFixtures.verifier(99)) } }
    }

    private fun attemptOf(folded: String): SigninAttemptStore.AttemptInfo? =
        runBlocking { store.attempts.attemptOf(folded) }

    /** [registerCall] fails under the forced drop failure, creates no account and leaves the row; it works once the trigger is gone. */
    private fun assertDropIsAtomic(what: String, registerCall: () -> Unit) {
        wrongTries("carol", 5)
        val before = attemptOf("carol")
        assertEquals("sync-api: five wrong tries are counted", 5L, before!!.wrongCount)
        runSql(temp, dropTrigger)

        val failure = TestDatabases.expectFailure<SQLException>("$what under a forced drop failure") { registerCall() }

        assertTrue("sync-api: the failure must be the forced one: ${failure.message}", failure.message.orEmpty().contains("forced"))
        assertEquals("sync-api: the account row must roll back with the failed drop ($what)", 0L, AccountFixtures.accountCount(temp))
        assertEquals("sync-api: the attempts row must be as it was ($what)", before, attemptOf("carol"))

        runSql(temp, "DROP TRIGGER forced_drop_failure")
        registerCall()
        assertEquals("sync-api: the account exists once the trigger is gone ($what)", 1L, AccountFixtures.accountCount(temp))
        assertEquals("sync-api: the row is dropped once the trigger is gone ($what)", null, attemptOf("carol"))
    }

    @Test
    fun `a failed drop in register leaves no account and keeps the row`() {
        assertDropIsAtomic("register") {
            AccountFixtures.registered(
                runBlocking {
                    store.register("carol", AccountFixtures.salt(1), AccountFixtures.validKdf, 1, AccountFixtures.verifier(1))
                },
            )
        }
    }

    @Test
    fun `a failed drop in registerIfOpen leaves no account and keeps the row`() {
        assertDropIsAtomic("registerIfOpen") {
            val result = runBlocking {
                store.registerIfOpen("carol", AccountFixtures.salt(1), AccountFixtures.validKdf, 1, AccountFixtures.verifier(1))
            }
            assertTrue("sync-api: registerIfOpen registers the first account: $result", result is RegisterIfOpenResult.Registered)
        }
    }
}
