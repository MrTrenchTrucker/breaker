package dev.breaker.server.syncapi.db

import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.sqlite.ProgressHandler

private const val FILE = 1L

/** The rebuild holds its copy in memory, and the connection's own setting is back afterwards, however it ended. */
internal class VacuumInMemoryTest : TempDatabaseTest() {

    private val limit = Duration.ofSeconds(60)

    /** A database well over SQLite's page cache, on a connection that is set to use temporary files. */
    private fun filled(): TempDatabase {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            connection.createStatement().use { statement ->
                statement.execute("PRAGMA temp_store = $FILE")
                statement.execute("CREATE TABLE ballast (x BLOB)")
                statement.execute(
                    "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 5000) " +
                        "INSERT INTO ballast SELECT randomblob(4000) FROM n",
                )
            }
        }
        return temp
    }

    private fun setting(temp: TempDatabase): Long =
        inTransaction(temp) { TestDatabases.longs(it, "PRAGMA temp_store").single() }

    // SQLite's temporary files that this process holds open; it removes their names at once.
    private fun temporaryFiles(): Set<String> = Files.list(Path.of("/proc/self/fd")).use { entries ->
        val open = HashSet<String>()
        for (entry in entries) {
            val target = runCatching { Files.readSymbolicLink(entry).toString() }.getOrNull()
            if (target != null && "etilqs" in target) open.add(target)
        }
        open
    }

    @Test(timeout = 120_000)
    fun `the rebuild opens no temporary file`() {
        val temp = filled()
        // The control: the same look sees the file of a rebuild that uses one.
        val seenWithFiles = HashSet<String>()
        DriverManager.getConnection("jdbc:sqlite:${temp.file}").use { other ->
            other.createStatement().use { it.execute("PRAGMA temp_store = $FILE") }
            ProgressHandler.setHandler(
                other,
                1000,
                object : ProgressHandler() {
                    override fun progress(): Int {
                        seenWithFiles.addAll(temporaryFiles())
                        return 0
                    }
                },
            )
            other.createStatement().use { it.execute("VACUUM") }
            ProgressHandler.clearHandler(other)
        }
        assertTrue("the look sees a temporary file where there is one", seenWithFiles.isNotEmpty())

        val before = temporaryFiles()
        val seen = HashSet<String>()
        var looks = 0
        runBlocking {
            temp.db.vacuum(limit) {
                looks++
                seen.addAll(temporaryFiles() - before)
            }
        }
        assertTrue("looked at while it ran", looks > 0)
        assertEquals(emptySet<String>(), seen)
    }

    @Test(timeout = 120_000)
    fun `the old setting is back after a rebuild that went through`() {
        val temp = filled()
        runBlocking { temp.db.vacuum(limit) }
        assertEquals(FILE, setting(temp))
    }

    @Test(timeout = 120_000)
    fun `the old setting is back after a rebuild that was stopped`() {
        val temp = filled()
        assertThrows(SQLException::class.java) { runBlocking { temp.db.vacuum(Duration.ZERO) } }
        assertEquals(FILE, setting(temp))
    }

    @Test(timeout = 120_000)
    fun `the old setting is back after a rebuild that failed`() {
        val temp = filled()
        // A read that is not finished: SQLite refuses to rebuild under it.
        val reading = inTransaction(temp) { connection ->
            connection.createStatement().also { it.executeQuery("SELECT x FROM ballast").next() }
        }
        try {
            val failure = assertThrows(SQLException::class.java) { runBlocking { temp.db.vacuum(limit) } }
            assertTrue("${failure.message}", "in progress" in failure.message.orEmpty())
        } finally {
            reading.close()
        }
        assertEquals(FILE, setting(temp))
    }
}
