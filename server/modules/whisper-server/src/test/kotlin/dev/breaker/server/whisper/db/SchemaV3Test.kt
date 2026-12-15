package dev.breaker.server.whisper.db

import java.sql.Connection
import java.sql.SQLException
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class SchemaV3Test : TempDatabaseTest() {
    private val sealed68: String = "Zm9v".repeat(17)
    private val key44: String = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val insertOutboxSql = "INSERT INTO sealed_outbox (forward_id, account_id, sealed_b64, created_at_ms, attempts) VALUES (?, ?, ?, ?, ?)"
    private val insertTargetSql = "INSERT INTO job_seal_targets (job_id, box_pubkey) VALUES (?, ?)"

    private fun forwardId(n: Long): String = UUID(n, n).toString()
    private fun insertJob(temp: TempDatabase): Long = inTransaction(temp) { connection ->
        TestDatabases.insertJobRow(connection, TestDatabases.validJobRow())
        TestDatabases.longs(connection, "SELECT max(id) FROM jobs").single()
    }

    private fun refusalOf(temp: TempDatabase, write: (Connection) -> Unit): SQLException? = try {
        inTransaction(temp, write)
        null
    } catch (failure: SQLException) {
        failure
    }

    private fun outboxRefusal(temp: TempDatabase, forward: String, account: Long, sealed: String, attempts: Long = 0L): SQLException? =
        refusalOf(temp) { connection ->
            connection.prepareStatement(insertOutboxSql).use { s ->
                s.setString(1, forward); s.setLong(2, account); s.setString(3, sealed); s.setLong(4, 1_000L); s.setLong(5, attempts)
                s.executeUpdate()
            }
        }

    private fun targetRefusal(temp: TempDatabase, jobId: Long, key: String): SQLException? = refusalOf(temp) { connection ->
        connection.prepareStatement(insertTargetSql).use { s ->
            s.setLong(1, jobId)
            s.setString(2, key)
            s.executeUpdate()
        }
    }

    private fun assertRefusedByCheck(what: String, failure: SQLException?) {
        assertNotNull("whisper-server: $what must be refused", failure)
        val reason = failure?.message.orEmpty()
        assertTrue("whisper-server: $what must be refused by a CHECK, was: $reason", reason.contains("CHECK"))
    }

    @Test
    fun `a fresh database lists the five tables in order and ends at version 3`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals(
                "whisper-server: tables after every migration",
                listOf("job_languages", "job_seal_targets", "jobs", "sealed_outbox", "sqlite_sequence"),
                TestDatabases.tableNames(connection),
            )
            assertEquals("whisper-server: the schema version", 3, TestDatabases.userVersion(connection))
        }
    }

    @Test
    fun `the new tables have their columns in order`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals("whisper-server: the seal target columns", listOf("job_id", "box_pubkey"), TestDatabases.columnNames(connection, "job_seal_targets"))
            assertEquals("whisper-server: the outbox columns", listOf("forward_id", "account_id", "sealed_b64", "created_at_ms", "attempts"), TestDatabases.columnNames(connection, "sealed_outbox"))
        }
    }

    @Test
    fun `the outbox has no foreign key, the seal target table references jobs, and the outbox index exists`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals("whisper-server: the outbox must have no foreign key", listOf(0L), TestDatabases.longs(connection, "SELECT count(*) FROM pragma_foreign_key_list('sealed_outbox')"))
            assertEquals("whisper-server: the seal target table must reference exactly jobs", listOf("jobs"), TestDatabases.strings(connection, "SELECT \"table\" FROM pragma_foreign_key_list('job_seal_targets')"))
            assertEquals("whisper-server: the outbox index", listOf("sealed_outbox_created"), TestDatabases.strings(connection, "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'sealed_outbox_created'"))
        }
    }

    @Test
    fun `a seal target key that is not 44 characters is refused and a 44 character one is accepted`() {
        val temp = openTemp()
        val jobId = insertJob(temp)
        for (bad in listOf(0, 43, 45)) {
            assertRefusedByCheck("a seal target of $bad characters", targetRefusal(temp, jobId, "A".repeat(bad)))
        }
        assertEquals("whisper-server: a 44 character seal target was refused", null, targetRefusal(temp, jobId, key44))
    }

    @Test
    fun `deleting a job deletes its seal target`() {
        val temp = openTemp()
        val jobId = insertJob(temp)
        assertEquals("whisper-server: the seal target must be stored", null, targetRefusal(temp, jobId, key44))
        inTransaction(temp) { connection ->
            connection.createStatement().use { it.executeUpdate("DELETE FROM jobs WHERE id = $jobId") }
            assertEquals("whisper-server: the seal target must go with its job", listOf(0L), TestDatabases.longs(connection, "SELECT count(*) FROM job_seal_targets"))
        }
    }

    @Test
    fun `a forward id that is not 36 characters is refused and a 36 character one is accepted`() {
        val temp = openTemp()
        val id = forwardId(1L)
        assertRefusedByCheck("a 35 character forward id", outboxRefusal(temp, id.dropLast(1), 1L, sealed68))
        assertRefusedByCheck("a 37 character forward id", outboxRefusal(temp, id + "0", 1L, sealed68))
        assertEquals("whisper-server: a 36 character forward id was refused", null, outboxRefusal(temp, id, 1L, sealed68))
    }

    @Test
    fun `an account id of zero or below and a negative attempt count are refused`() {
        val temp = openTemp()
        for (bad in listOf(0L, -1L)) {
            assertRefusedByCheck("an account id of $bad", outboxRefusal(temp, forwardId(1L), bad, sealed68))
        }
        assertRefusedByCheck("an attempt count of -1", outboxRefusal(temp, forwardId(2L), 1L, sealed68, -1L))
    }

    @Test
    fun `sealed text outside the bounds or not a multiple of four is refused`() {
        val temp = openTemp()
        assertRefusedByCheck("a sealed text of 64 characters", outboxRefusal(temp, forwardId(1L), 1L, "Zm9v".repeat(16)))
        assertRefusedByCheck("a sealed text of 67 characters", outboxRefusal(temp, forwardId(2L), 1L, "Zm9v".repeat(16) + "Zm9"))
        assertRefusedByCheck("a sealed text of 73 characters", outboxRefusal(temp, forwardId(3L), 1L, "Zm9v".repeat(18) + "Z"))
        assertRefusedByCheck("a sealed text of 1048496 characters", outboxRefusal(temp, forwardId(4L), 1L, "Zm9v".repeat(262124)))
    }

    @Test
    fun `sealed text at the smallest and largest accepted lengths is stored`() {
        val temp = openTemp()
        assertEquals("whisper-server: a sealed text of 68 characters was refused", null, outboxRefusal(temp, forwardId(5L), 1L, sealed68))
        assertEquals("whisper-server: a sealed text of 1048492 characters was refused", null, outboxRefusal(temp, forwardId(6L), 1L, "Zm9v".repeat(262123)))
    }

    @Test
    fun `a version 2 file with a job upgrades in place and keeps the job`() {
        val first = openTemp(Migrations.ALL.take(2))
        val id = insertJob(first)
        inTransaction(reopen(first)) { connection ->
            assertEquals("whisper-server: the upgraded version", 3, TestDatabases.userVersion(connection))
            assertEquals("whisper-server: the job must survive the upgrade", listOf(id), TestDatabases.longs(connection, "SELECT id FROM jobs"))
        }
    }
}
