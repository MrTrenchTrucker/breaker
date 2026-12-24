package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.Disk
import dev.breaker.server.syncapi.db.Migrations
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before

internal const val OLD_NAME = "name-deleted-before-secure-delete"
internal const val KEPT_ROWS = 5

/** A disk whose answers the test sets. */
internal class FakeDisk(
    private val databaseFolder: Path,
    private val databaseFree: Long = Long.MAX_VALUE,
) : Disk {
    override fun freeIn(folder: Path): Long = if (folder == databaseFolder) databaseFree else 0L
}

/** A database file of an earlier version, and what the clean-up wrote to the log. */
internal abstract class OldBytesFixtures : TempDatabaseTest() {

    protected val lines = ArrayList<String>()
    private val logger = Logger.getLogger("dev.breaker.server.syncapi.oldbytes")
    private val capture = object : Handler() {
        override fun publish(record: LogRecord) {
            lines.add(record.message)
        }

        override fun flush() = Unit

        override fun close() = Unit
    }

    @Before
    fun listen() {
        logger.addHandler(capture)
    }

    @After
    fun forget() {
        logger.removeHandler(capture)
    }

    /** Some rows that stay, and some of [OLD_NAME] that are deleted with `secure_delete` off. */
    protected fun writeOldRows(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.execute("PRAGMA secure_delete = OFF")
            for (number in 1..40 + KEPT_ROWS) {
                val name = if (number <= KEPT_ROWS) "kept-name" else OLD_NAME
                statement.execute(
                    "INSERT INTO signin_attempts (username_lower, address_key, wrong_count, locked_until_ms, " +
                        "last_attempt_ms) VALUES ('$name', 'address-$number', 1, 0, 1)",
                )
            }
            statement.execute("DELETE FROM signin_attempts WHERE username_lower = '$OLD_NAME'")
        }
    }

    protected fun oldFile(): TempDatabase {
        val temp = openTemp()
        DriverManager.getConnection("jdbc:sqlite:${temp.file}").use { writeOldRows(it) }
        assertTrue("the old bytes are there to begin with", holds(temp.directory))
        return temp
    }

    /**
     * A .db of one page and a long -wal that is never emptied, with every row in the log only: copied while
     * the writer is still open. Returns the folder; the file is `old.db`.
     */
    protected fun logOnlyFiles(): Path {
        val written = openTemp().directory
        val folder = openTemp().directory
        DriverManager.getConnection("jdbc:sqlite:${written.resolve("writer.db")}").use { writer ->
            writer.createStatement().use { statement ->
                statement.execute("PRAGMA journal_mode = WAL")
                statement.execute("PRAGMA wal_autocheckpoint = 0")
            }
            Migrations.migrate(writer, Migrations.ALL)
            writeOldRows(writer)
            writer.createStatement().use { statement ->
                statement.execute("CREATE TABLE ballast (x BLOB)")
                statement.execute(
                    "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 400) " +
                        "INSERT INTO ballast SELECT randomblob(4000) FROM n",
                )
            }
            Files.copy(written.resolve("writer.db"), folder.resolve("old.db"))
            Files.copy(written.resolve("writer.db-wal"), folder.resolve("old.db-wal"))
        }
        return folder
    }

    protected fun holds(folder: Path): Boolean =
        AccountFixtures.filesContaining(folder, OLD_NAME.toByteArray(Charsets.US_ASCII)).isNotEmpty()

    protected fun marks(connection: Connection): Long = TestDatabases.longs(
        connection,
        "SELECT count(*) FROM server_settings WHERE setting_key = 'old_bytes_cleared'",
    ).single()

    protected fun marks(temp: TempDatabase): Long = inTransaction(temp) { marks(it) }
}
