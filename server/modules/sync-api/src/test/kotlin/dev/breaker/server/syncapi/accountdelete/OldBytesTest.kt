package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.db.SqliteDatabase
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.db.clearOldBytes
import java.nio.file.Files
import java.sql.DriverManager
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an earlier version deleted is cleared at the start, and no failure of that stops a start. */
internal class OldBytesTest : OldBytesFixtures() {

    @Test
    fun `what was deleted before is in neither file afterwards`() {
        val temp = oldFile()
        runBlocking { clearOldBytes(temp.db, temp.file.toString()) }
        assertFalse(holds(temp.directory))
        assertEquals(1L, marks(temp))
        assertTrue("$lines", lines.isEmpty())
        runBlocking { clearOldBytes(temp.db, temp.file.toString()) }
        assertEquals("a second start writes no second mark", 1L, marks(temp))
    }

    @Test
    fun `rows that stand only in the log are cleared the same way`() {
        val folder = logOnlyFiles()
        val file = folder.resolve("old.db")
        assertEquals("one page", 4096L, Files.size(file))
        assertTrue(Files.size(folder.resolve("old.db-wal")) > 1_500_000)
        assertTrue("readable in the log to begin with", holds(folder))
        SqliteDatabase.open(file.toString()).use { db ->
            runBlocking { clearOldBytes(db, file.toString()) }
            assertFalse(holds(folder))
            assertEquals(0L, Files.size(folder.resolve("old.db-wal")))
            runBlocking {
                db.transaction { connection ->
                    assertEquals(
                        KEPT_ROWS.toLong(),
                        TestDatabases.longs(connection, "SELECT count(*) FROM signin_attempts").single(),
                    )
                    assertEquals(400L, TestDatabases.longs(connection, "SELECT count(*) FROM ballast").single())
                    assertEquals(1L, marks(connection))
                }
            }
        }
    }

    @Test
    fun `a log that is held leaves no mark and the next start does it`() {
        val temp = oldFile()
        DriverManager.getConnection("jdbc:sqlite:${temp.file}").use { reader ->
            reader.createStatement().use { it.execute("BEGIN") }
            reader.createStatement().use { it.executeQuery("SELECT count(*) FROM accounts").use { rows -> rows.next() } }
            runBlocking { clearOldBytes(temp.db, temp.file.toString()) }
            assertEquals(0L, marks(temp))
            assertEquals(1, lines.size)
        }
        runBlocking { clearOldBytes(temp.db, temp.file.toString()) }
        assertEquals(1L, marks(temp))
        assertFalse(holds(temp.directory))
    }

    @Test(timeout = 120_000)
    fun `a rebuild that is stopped part-way leaves the database whole and unmarked`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE ballast (x BLOB)")
                statement.execute(
                    "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 10000) " +
                        "INSERT INTO ballast SELECT randomblob(4000) FROM n",
                )
            }
        }
        // No time at all: it is stopped at the first call of the progress handler, which comes after the rebuild
        // has begun.
        runBlocking { clearOldBytes(temp.db, temp.file.toString(), limit = Duration.ZERO, largest = Long.MAX_VALUE) }
        assertEquals("one line at this start", 1, lines.size)
        assertTrue("$lines", "the time limit" in lines.single() && "next start" in lines.single())
        assertEquals(0L, marks(temp))
        inTransaction(temp) { connection ->
            assertEquals(listOf("ok"), TestDatabases.strings(connection, "PRAGMA integrity_check"))
            assertEquals(10_000L, TestDatabases.longs(connection, "SELECT count(*) FROM ballast").single())
            connection.createStatement().use { it.execute("INSERT INTO ballast VALUES (x'01')") }
        }
        val size = Files.size(temp.file) + Files.size(temp.directory.resolve("sync-api.db-wal"))
        val start = System.nanoTime()
        // The log of this test database is as large as the database: together they are over the size cap.
        runBlocking { clearOldBytes(temp.db, temp.file.toString(), largest = Long.MAX_VALUE) }
        println("clean-up of ${size / 1_048_576} MiB (.db and -wal) took ${(System.nanoTime() - start) / 1_000_000} ms")
        assertEquals(1L, marks(temp))
    }

    @Test
    fun `a database that fails does not stop the start`() {
        val temp = openTemp()
        temp.db.close()
        runBlocking { clearOldBytes(temp.db, temp.file.toString()) }
        assertEquals(1, lines.size)
    }
}
