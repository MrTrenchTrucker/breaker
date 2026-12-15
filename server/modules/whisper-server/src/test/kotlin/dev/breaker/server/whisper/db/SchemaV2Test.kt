package dev.breaker.server.whisper.db

import java.sql.SQLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema version 2 adds `job_languages`: one optional language per job, kept apart from `jobs` so
 * the jobs columns keep their storage order (audio last). A row needs a real job, holds 2 to 3
 * lower-case letters, and goes with its job; a version 1 file is upgraded in place.
 */
internal class SchemaV2Test : TempDatabaseTest() {

    private fun refusal(temp: TempDatabase, sql: String): SQLException? = try {
        inTransaction(temp) { connection -> connection.createStatement().use { it.executeUpdate(sql) } }
        null
    } catch (failure: SQLException) {
        failure
    }

    private fun insertJob(temp: TempDatabase): Long = inTransaction(temp) { connection ->
        TestDatabases.insertJobRow(connection, TestDatabases.validJobRow())
        TestDatabases.longs(connection, "SELECT max(id) FROM jobs").single()
    }

    @Test
    fun `a fresh database has the language table with its two columns in order`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals(
                "whisper-server: tables after every migration, widened by schema 3 (sealed outbox)",
                listOf("job_languages", "job_seal_targets", "jobs", "sealed_outbox", "sqlite_sequence"),
                TestDatabases.tableNames(connection),
            )
            assertEquals(
                "whisper-server: the language table columns",
                listOf("job_id", "language"),
                TestDatabases.columnNames(connection, "job_languages"),
            )
            assertEquals(
                "whisper-server: the schema version, widened by schema 3 (sealed outbox)",
                3,
                TestDatabases.userVersion(connection),
            )
        }
    }

    @Test
    fun `the jobs columns keep their version 1 order with the audio last`() {
        val temp = openTemp()
        val columns = inTransaction(temp) { connection -> TestDatabases.columnNames(connection, "jobs") }
        assertEquals("whisper-server: the audio must stay the last jobs column", "audio", columns.last())
        assertEquals("whisper-server: version 2 adds no jobs column", 10, columns.size)
    }

    @Test
    fun `a usable language for a real job is stored`() {
        val temp = openTemp()
        val id = insertJob(temp)
        val failure = refusal(temp, "INSERT INTO job_languages (job_id, language) VALUES ($id, 'yue')")
        assertEquals("whisper-server: a valid language row was refused: ${failure?.message}", null, failure)
    }

    @Test
    fun `a language row for a missing job is refused`() {
        val temp = openTemp()
        val failure = refusal(temp, "INSERT INTO job_languages (job_id, language) VALUES (999, 'en')")
        assertNotNull("whisper-server: a language row without its job must be refused", failure)
        assertTrue("whisper-server: refused by the foreign key: ${failure!!.message}", failure.message.orEmpty().contains("FOREIGN KEY"))
    }

    @Test
    fun `a language that is not two or three lower-case letters is refused by its check`() {
        val temp = openTemp()
        val id = insertJob(temp)
        for (bad in listOf("e", "engl", "EN", "e1", "")) {
            val failure = refusal(temp, "INSERT INTO job_languages (job_id, language) VALUES ($id, '$bad')")
            assertNotNull("whisper-server: language '$bad' must be refused", failure)
            assertTrue("whisper-server: '$bad' refused by the CHECK: ${failure!!.message}", failure.message.orEmpty().contains("CHECK"))
        }
    }

    @Test
    fun `deleting a job deletes its language`() {
        val temp = openTemp()
        val id = insertJob(temp)
        inTransaction(temp) { connection ->
            connection.createStatement().use { it.executeUpdate("INSERT INTO job_languages (job_id, language) VALUES ($id, 'en')") }
            connection.createStatement().use { it.executeUpdate("DELETE FROM jobs WHERE id = $id") }
            assertEquals(
                "whisper-server: the language must go with its job",
                listOf(0L),
                TestDatabases.longs(connection, "SELECT count(*) FROM job_languages"),
            )
        }
    }

    @Test
    fun `a version 1 file with a queued job is upgraded and keeps the job`() {
        val first = openTemp(listOf(SchemaV1.MIGRATION))
        val id = insertJob(first)
        val second = reopen(first)
        inTransaction(second) { connection ->
            assertEquals(
                "whisper-server: the upgraded version, widened by schema 3 (sealed outbox)",
                3,
                TestDatabases.userVersion(connection),
            )
            assertEquals("whisper-server: the queued job must survive", listOf(id), TestDatabases.longs(connection, "SELECT id FROM jobs"))
            assertEquals(
                "whisper-server: an old job has no language",
                listOf(0L),
                TestDatabases.longs(connection, "SELECT count(*) FROM job_languages"),
            )
        }
    }
}
