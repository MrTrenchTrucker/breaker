package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.SqliteDatabase
import java.sql.Connection

/** An upload for an account that has been deleted. Nothing is written. */
internal class AccountGoneException : RuntimeException("whisper-server: the account is gone")

// sync-api waits 3 s for the whole answer, so a busy log must not hold it back for the connection's 5 s.
private const val TRUNCATE_WAIT_MS: Int = 500

/**
 * Removes everything an account holds here: its jobs in every state (their languages and seal targets go with them)
 * and its sealed copies that wait for delivery. It also keeps the ids of the accounts that are gone for good, so
 * that an upload that arrives late stores nothing. The set lives in memory: a restart also ends every upload that
 * is under way, and an account id is never used again. The set is only touched inside a transaction, and all
 * transactions run on the one lane of the database.
 */
internal class AccountErase(private val db: SqliteDatabase) {
    private val gone = HashSet<Long>()

    /** To be called inside the transaction that inserts a job for [accountId]. */
    fun refuseGone(accountId: Long) {
        if (accountId in gone) throw AccountGoneException()
    }

    /**
     * Erases the rows of [accountId] and, with [forGood], refuses its later uploads. False means that the rows
     * are gone, but a reader keeps the write-ahead log busy, so erased bytes are still in it. Every later call
     * empties the log again, as does the next purge tick.
     */
    suspend fun erase(accountId: Long, forGood: Boolean): Boolean {
        db.transaction<Unit> { connection ->
            delete(connection, JobSql.DELETE_ACCOUNT_JOBS, accountId)
            delete(connection, JobSql.DELETE_ACCOUNT_OUTBOX, accountId)
            if (forGood) gone.add(accountId)
        }
        // Also with no row deleted: an earlier call can leave the log full.
        return db.checkpointTruncate(busyWaitMs = TRUNCATE_WAIT_MS)
    }

    private fun delete(connection: Connection, sql: String, accountId: Long) {
        connection.prepareStatement(sql).use { statement ->
            statement.setLong(1, accountId)
            statement.executeUpdate()
        }
    }
}
