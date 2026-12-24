package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.KdfBounds
import dev.breaker.server.syncapi.accounts.KeyBundle
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.RegisterResult
import dev.breaker.server.syncapi.accounts.VerifyResult
import dev.breaker.server.syncapi.db.PendingSealedStore
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SECOND = "bystander"
private const val TEXT_OF_TARGET = "ciphertext-of-the-deleted-person"
private const val DEK_OF_TARGET = "wrapped-dek-of-the-deleted-person"

/** A full account beside a second full account: after the delete nothing of the first is anywhere. */
internal class AccountDeleteNothingLeftTest : TempDatabaseTest() {

    private fun bytes(text: String, size: Int): ByteArray = text.padEnd(size, '.').toByteArray(Charsets.US_ASCII)

    // The table takes client ids of 36 characters.
    private fun clientId(word: String, name: String): String = "$word-$name".padEnd(36, '0')

    /** Fills every table that can hold something of an account. */
    private fun fill(rig: DeleteRig, id: Long, name: String, text: String, dek: String): List<String> {
        val session = rig.session(id)
        val agent = rig.agent(id)
        runBlocking {
            rig.accounts.storeKeys(id, KeyBundle(bytes(dek, 60), bytes("box-$name", 60), bytes("pub-$name", 32)))
            val transcriptions = SyncRouteTestSupport.newStore(rig.temp)
            transcriptions.push(id, clientId("one", name), 1, text)
            transcriptions.push(id, clientId("two", name), 1, text)
            transcriptions.delete(id, clientId("two", name))
            HandoffFixtures.handoffStore(rig.temp, rig.tokens, AccountFixtures.fixedClock)
                .start(id, "c".repeat(43), ByteArray(113) { 1 })
            PendingSealedStore(rig.temp.db).insert(id, "sealed-$name", "box", "2030-01-01T00:00:00.000Z")
            rig.accounts.verify(name, AccountFixtures.verifier(99), "10.0.0.9")
            RateLimitCounterStore(rig.temp.db, AccountFixtures.fixedClock).check("sync", "acct:$id", 600)
        }
        rig.sql(
            "INSERT INTO reset_codes (account_id, code_hash, issued_at_ms, expires_at_ms) " +
                "VALUES ($id, randomblob(32), 1, 2)",
        )
        return listOf(session, agent)
    }

    private fun mentions(row: List<Any?>, id: Long, name: String): Boolean =
        row.any { cell -> cell == id || (cell is String && (cell.contains(name) || cell.contains("$id"))) }

    /** The tables with a foreign key to accounts, or with a column that names one. */
    private fun accountTables(rig: DeleteRig): Set<String> = inTransaction(rig.temp) { connection ->
        fun column(sql: String, name: String): List<String> =
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { rows ->
                    val values = ArrayList<String>()
                    while (rows.next()) values.add(rows.getString(name))
                    values
                }
            }
        TestDatabases.tableNames(connection).filter { table ->
            "accounts" in column("PRAGMA foreign_key_list(\"$table\")", "table") ||
                column("PRAGMA table_info(\"$table\")", "name").any {
                    it in setOf("account_id", "owner_account_id", "username_lower")
                }
        }.toSet()
    }

    @Test
    fun `no table holds the number or the name and the second account keeps every row`() {
        val rig = DeleteRig(openTemp())
        val (rootId, targetId) = rig.seed()
        val secondId = rig.register(SECOND, 3)
        val tokens = fill(rig, targetId, TARGET, TEXT_OF_TARGET, DEK_OF_TARGET)
        fill(rig, secondId, SECOND, "text-of-the-second", "dek-of-the-second")
        val before = rig.rows()
        val tablesOfTarget = before.filterValues { rows -> rows.any { mentions(it, targetId, TARGET) } }.keys
        // Every table that can name an account is taken from the database itself and has to be filled here:
        // a new one without a cascade must not pass for being empty.
        val named = accountTables(rig)
        assertTrue("$named", named.containsAll(listOf("accounts", "tokens", "transcriptions", "signin_attempts")))
        assertEquals("tables of accounts that hold no row of the target", emptySet<String>(), named - tablesOfTarget)
        assertTrue("its counter row", "rate_limit_counters" in tablesOfTarget)

        assertEquals(DeleteOutcome.Deleted, runBlocking { rig.deleter().delete(rootId, TARGET) })

        val after = rig.rows()
        for ((table, rows) in after) {
            assertEquals("$table still holds the deleted account", emptyList<Any>(), rows.filter { mentions(it, targetId, TARGET) })
        }
        for ((table, rows) in before) {
            for (row in rows.filter { mentions(it, secondId, SECOND) }) {
                assertTrue("$table lost a row of the second account", row in after.getValue(table))
            }
        }
        for (token in tokens) assertFalse(rig.live(token))
        val signIn = runBlocking { rig.accounts.verify(TARGET, AccountFixtures.verifier(2)) }
        assertEquals(VerifyResult.Rejected, signIn)
    }

    @Test
    fun `the same name signs up again with a new number and nothing of the old account`() {
        val rig = DeleteRig(openTemp())
        val (rootId, targetId) = rig.seed()
        fill(rig, targetId, TARGET, TEXT_OF_TARGET, DEK_OF_TARGET)
        runBlocking { rig.deleter().delete(rootId, TARGET) }
        val again = runBlocking {
            rig.accounts.register(
                TARGET,
                AccountFixtures.salt(8),
                AccountFixtures.validKdf,
                KdfBounds.REQUIRED_KDF_VERSION,
                AccountFixtures.verifier(8),
            )
        }
        val newId = (again as RegisterResult.Registered).accountId
        assertNotEquals(targetId, newId)
        val kept = inTransaction(rig.temp) {
            TestDatabases.longs(it, "SELECT count(*) FROM transcriptions WHERE account_id = $newId").single()
        }
        assertEquals(0L, kept)
    }

    @Test
    fun `the database file and its log keep no byte of the deleted account`() {
        val temp = openTemp()
        val rig = DeleteRig(temp)
        val (rootId, targetId) = rig.seed()
        fill(rig, targetId, TARGET, TEXT_OF_TARGET, DEK_OF_TARGET)
        val needles = listOf(TARGET, TEXT_OF_TARGET, DEK_OF_TARGET).map { it.toByteArray(Charsets.US_ASCII) }
        for (needle in needles) {
            assertTrue("written before the delete", AccountFixtures.filesContaining(temp.directory, needle).isNotEmpty())
        }
        assertEquals(DeleteOutcome.Deleted, runBlocking { rig.deleter().delete(rootId, TARGET) })
        for (needle in needles) {
            assertEquals(String(needle), emptyList<String>(), AccountFixtures.filesContaining(temp.directory, needle))
        }
    }

    @Test
    fun `a log held by a reader leaves the delete unfinished until the sweep can empty it`() {
        val temp = openTemp()
        val rig = DeleteRig(temp)
        val (rootId, targetId) = rig.seed()
        DriverManager.getConnection("jdbc:sqlite:${temp.file}").use { reader ->
            // A reader in the middle of a read keeps the log from being truncated.
            reader.createStatement().use { it.execute("BEGIN") }
            reader.createStatement().use { it.executeQuery("SELECT count(*) FROM accounts").use { rows -> rows.next() } }
            assertEquals(DeleteOutcome.Finishing, runBlocking { rig.deleter().delete(rootId, TARGET) })
            assertEquals(listOf(targetId), rig.unfinished())
            assertEquals("the second round is made", listOf(targetId to false, targetId to true), rig.speech.calls)
        }
        runBlocking { rig.deleter().finishLeftovers() }
        assertTrue(rig.unfinished().isEmpty())
        val name = TARGET.toByteArray(Charsets.US_ASCII)
        assertEquals(emptyList<String>(), AccountFixtures.filesContaining(temp.directory, name))
    }

    @Test
    fun `the database is opened with secure_delete on`() {
        val temp = openTemp()
        val value = inTransaction(temp) { TestDatabases.longs(it, "PRAGMA secure_delete").single() }
        assertEquals(1L, value)
    }
}
