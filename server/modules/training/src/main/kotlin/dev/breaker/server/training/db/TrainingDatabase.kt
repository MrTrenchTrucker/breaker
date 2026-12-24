package dev.breaker.server.training.db

import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/**
 * One SQLite connection, reached through one single-lane dispatcher, the same shape as
 * whisper-server's database: every [transaction] runs start to finish before the next begins.
 *
 * Samples and models are stored as BLOBs, so one transaction covers a sample count check and
 * its insert, and a delete is one statement. secure_delete is on, so a deleted sample's pages
 * are zeroed in the file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TrainingDatabase private constructor(private val connection: Connection) : AutoCloseable {

    private val dispatcher = Dispatchers.IO.limitedParallelism(1)

    suspend fun <T> transaction(block: (Connection) -> T): T = withContext(dispatcher) {
        check(!connection.isClosed) { "training: the database is closed" }
        connection.run("BEGIN IMMEDIATE")
        try {
            val result = block(connection)
            connection.run("COMMIT")
            result
        } catch (failure: Throwable) {
            try {
                connection.run("ROLLBACK")
            } catch (rollbackFailure: Exception) {
                failure.addSuppressed(rollbackFailure)
            }
            throw failure
        }
    }

    /**
     * Writes the write-ahead log into the database file and empties it, because its frames keep copies
     * of erased pages. Outside a transaction (the pragma cannot run inside one), on the same single
     * lane. Best effort: a reader that holds the log open makes the pragma report busy in its result
     * row, or it fails; both answer false, and the caller's committed change stands. It waits for a
     * reader at most [CHECKPOINT_WAIT_MILLIS], less than the caller of the erase waits for its answer,
     * and then puts the connection's own wait back.
     */
    suspend fun truncateLog(): Boolean = withContext(dispatcher) {
        check(!connection.isClosed) { "training: the database is closed" }
        try {
            val usual = checkNotNull(readInt(connection, "PRAGMA busy_timeout")) { "training: no busy_timeout" }
            connection.run("PRAGMA busy_timeout = $CHECKPOINT_WAIT_MILLIS")
            try {
                connection.createStatement().use { s ->
                    // The first column is 1 when the checkpoint is blocked.
                    s.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)").use { r -> r.next() && r.getInt(1) == 0 }
                }
            } finally {
                connection.run("PRAGMA busy_timeout = $usual")
            }
        } catch (_: SQLException) {
            false
        }
    }

    fun isClosed(): Boolean = connection.isClosed

    override fun close() {
        connection.close()
    }

    companion object {
        /** The schema version this code writes and reads. */
        const val SCHEMA_VERSION = 1

        private const val CHECKPOINT_WAIT_MILLIS = 500

        /** [path] is a file path or ":memory:". The schema exists when this returns. */
        fun open(path: String): TrainingDatabase {
            require(path.isNotBlank()) { "training: the database path is blank" }
            val inMemory = path == ":memory:"
            val connection = DriverManager.getConnection(if (inMemory) "jdbc:sqlite::memory:" else "jdbc:sqlite:$path")
            try {
                connection.run("PRAGMA foreign_keys = ON")
                connection.run("PRAGMA busy_timeout = 5000")
                connection.run("PRAGMA secure_delete = ON")
                check(readInt(connection, "PRAGMA secure_delete") == 1) { "training: could not turn on secure_delete" }
                if (!inMemory) {
                    val mode = connection.createStatement().use { s ->
                        s.executeQuery("PRAGMA journal_mode = WAL").use { r -> if (r.next()) r.getString(1) else null }
                    }
                    check(mode.equals("wal", ignoreCase = true)) { "training: could not switch the database to WAL" }
                }
                migrate(connection)
                return TrainingDatabase(connection)
            } catch (failure: Throwable) {
                try {
                    connection.close()
                } catch (closeFailure: Exception) {
                    failure.addSuppressed(closeFailure)
                }
                throw failure
            }
        }

        private fun migrate(connection: Connection) {
            when (val version = readInt(connection, "PRAGMA user_version")) {
                0 -> {
                    connection.run("BEGIN IMMEDIATE")
                    try {
                        Schema.V1.forEach { connection.run(it) }
                        connection.run("PRAGMA user_version = $SCHEMA_VERSION")
                        connection.run("COMMIT")
                    } catch (failure: Throwable) {
                        connection.run("ROLLBACK")
                        throw failure
                    }
                }
                SCHEMA_VERSION -> Unit
                else -> throw IllegalStateException("training: unknown database schema version $version")
            }
        }

        private fun readInt(connection: Connection, sql: String): Int? =
            connection.createStatement().use { s -> s.executeQuery(sql).use { r -> if (r.next()) r.getInt(1) else null } }
    }
}

internal fun Connection.run(sql: String) {
    createStatement().use { it.execute(sql) }
}

/** The tables. Every row carries the owning account id; no query reads a row without it. */
internal object Schema {
    val V1: List<String> = listOf(
        // One row per account that ever stored a sample. generation moves on every delete of the
        // samples, so a job that started before the delete can see that its samples are gone. An account
        // that is erased for good has no row.
        """
        CREATE TABLE accounts (
            account_id INTEGER PRIMARY KEY,
            generation INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE samples (
            account_id INTEGER NOT NULL,
            kind TEXT NOT NULL CHECK (kind IN ('wake', 'send')),
            sample_id TEXT NOT NULL,
            size_bytes INTEGER NOT NULL,
            bytes BLOB NOT NULL,
            PRIMARY KEY (account_id, kind, sample_id)
        )
        """.trimIndent(),
        // seq keeps the FIFO order of the queue across accounts.
        """
        CREATE TABLE jobs (
            seq INTEGER PRIMARY KEY AUTOINCREMENT,
            job_id TEXT NOT NULL UNIQUE,
            account_id INTEGER NOT NULL,
            state TEXT NOT NULL CHECK (state IN ('queued', 'running', 'done', 'failed')),
            failure TEXT CHECK (failure IN ('too_few_samples', 'training_error')),
            generation INTEGER NOT NULL,
            CHECK ((state = 'failed') = (failure IS NOT NULL))
        )
        """.trimIndent(),
        "CREATE INDEX jobs_by_account ON jobs (account_id, state)",
        // One current model per account: the one combined model of its newest done job.
        """
        CREATE TABLE models (
            account_id INTEGER PRIMARY KEY,
            job_id TEXT NOT NULL,
            sha256 TEXT NOT NULL,
            size_bytes INTEGER NOT NULL,
            samples_used INTEGER NOT NULL,
            bytes BLOB NOT NULL
        )
        """.trimIndent(),
    )
}
