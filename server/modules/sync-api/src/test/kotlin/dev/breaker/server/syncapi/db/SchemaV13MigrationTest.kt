package dev.breaker.server.syncapi.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class SchemaV13MigrationTest : TempDatabaseTest() {

    private val versionsOneToTwelve = listOf(
        SchemaV1.MIGRATION, SchemaV2.MIGRATION, SchemaV3.MIGRATION, SchemaV4.MIGRATION, SchemaV5.MIGRATION,
        SchemaV6.MIGRATION, SchemaV7.MIGRATION, SchemaV8.MIGRATION, SchemaV9.MIGRATION, SchemaV10.MIGRATION,
        SchemaV11.MIGRATION, SchemaV12.MIGRATION,
    )

    @Test
    fun `a fresh database ends at version 13`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals("sync-api: fresh database user_version", 13, TestDatabases.userVersion(connection))
        }
    }

    @Test
    fun `an upgrade from version 12 drops the old attempt rows`() {
        val first = openTemp(versionsOneToTwelve)
        inTransaction(first) { connection ->
            assertEquals("sync-api: setup database user_version", 12, TestDatabases.userVersion(connection))
        }
        execute(first, "INSERT INTO signin_attempts (username_lower, wrong_count, locked_until_ms, last_attempt_ms) VALUES ('alice', 3, 0, 1)")
        val second = reopen(first)
        inTransaction(second) { connection ->
            assertEquals("sync-api: user_version after the upgrade", 13, TestDatabases.userVersion(connection))
            assertEquals(
                "sync-api: the old attempt row is dropped",
                listOf(0L),
                TestDatabases.longs(connection, "SELECT count(*) FROM signin_attempts"),
            )
        }
    }

    @Test
    fun `the new signin_attempts table has the five columns in order`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals(
                "sync-api: signin_attempts columns",
                listOf("username_lower", "address_key", "wrong_count", "locked_until_ms", "last_attempt_ms"),
                TestDatabases.strings(connection, "SELECT name FROM pragma_table_info('signin_attempts')"),
            )
        }
    }

    @Test
    fun `the primary key is the name and the address key in that order`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals(
                "sync-api: primary key columns",
                listOf("username_lower", "address_key"),
                TestDatabases.strings(
                    connection,
                    "SELECT name FROM pragma_table_info('signin_attempts') WHERE pk > 0 ORDER BY pk",
                ),
            )
        }
    }

    @Test
    fun `the checks refuse a negative count and a negative lock`() {
        val temp = openTemp()
        assertRefused(temp, "a negative wrong_count", "CHECK constraint failed", insertSql("'alice', '', -1, 0, 1"))
        assertRefused(temp, "a negative locked_until_ms", "CHECK constraint failed", insertSql("'alice', '', 0, -1, 1"))
    }

    @Test
    fun `an address key of 64 characters is accepted and one of 65 is refused`() {
        val temp = openTemp()
        execute(temp, insertSql("'alice', '${"a".repeat(64)}', 0, 0, 1"))
        assertRefused(temp, "an address key of 65 characters", "CHECK constraint failed", insertSql("'alice', '${"a".repeat(65)}', 0, 0, 1"))
    }

    @Test
    fun `a repeated name and address pair is refused while the name row and a pair row coexist`() {
        val temp = openTemp()
        execute(temp, insertSql("'alice', '', 1, 0, 1"))
        execute(temp, insertSql("'alice', '10.0.0.1', 1, 0, 1"))
        assertRefused(temp, "a repeated name and address pair", "UNIQUE", insertSql("'alice', '10.0.0.1', 2, 0, 2"))
    }

    private fun insertSql(values: String): String =
        "INSERT INTO signin_attempts (username_lower, address_key, wrong_count, locked_until_ms, last_attempt_ms) VALUES ($values)"

    private fun execute(temp: TempDatabase, sql: String) {
        inTransaction(temp) { connection ->
            connection.createStatement().use { statement -> statement.executeUpdate(sql) }
        }
    }

    private fun assertRefused(temp: TempDatabase, case: String, expected: String, sql: String) {
        try {
            execute(temp, sql)
        } catch (failure: Exception) {
            assertTrue(
                "sync-api: $case was refused, but not with '$expected': ${failure.message}",
                failure.message.orEmpty().contains(expected, ignoreCase = true),
            )
            return
        }
        throw AssertionError("sync-api: the database accepted $case but was expected to refuse it")
    }
}
