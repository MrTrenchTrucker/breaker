package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.SqliteDatabase
import java.sql.ResultSet

// One row of the sealed outbox as read back: the sealed copy, when it was written, and how many
// delivery attempts it has had so far.
internal class SealedOutboxRow(val copy: SealedCopy, val createdAtMs: Long, val attempts: Int) {
    override fun toString(): String = "SealedOutboxRow(forwardId=${copy.forwardId}, attempts=$attempts)"
}

// The outbox of sealed copies that wait for delivery. Each method runs in one transaction. Times are
// passed in by the caller, and no checkpoint is run, because sealed text is not plaintext.
internal class SealedOutbox(private val db: SqliteDatabase) {

    /** The oldest rows first (created_at_ms, then forward_id), at most [limit]; limit must be 1..1000. */
    suspend fun oldest(limit: Int): List<SealedOutboxRow> {
        require(limit in 1..MAX_READ_LIMIT) {
            "whisper-server: the outbox read limit must be 1..$MAX_READ_LIMIT, was $limit"
        }
        return db.transaction<List<SealedOutboxRow>> { connection ->
            connection.prepareStatement(JobSql.SELECT_OUTBOX_OLDEST).use { statement ->
                statement.setInt(1, limit)
                statement.executeQuery().use { rows ->
                    val found = ArrayList<SealedOutboxRow>()
                    while (rows.next()) {
                        found.add(readRow(rows))
                    }
                    found
                }
            }
        }
    }

    /**
     * The oldest rows first, leaving out every row of [accountIds] entirely; at most [limit].
     * Used only after an account answered full: the excluded accounts' rows stay held, counted,
     * and untouched, so the next pass meets them again in the same order.
     */
    suspend fun oldestExcluding(limit: Int, accountIds: List<Long>): List<SealedOutboxRow> {
        require(limit in 1..MAX_READ_LIMIT) {
            "whisper-server: the outbox read limit must be 1..$MAX_READ_LIMIT, was $limit"
        }
        require(accountIds.isNotEmpty() && accountIds.size <= MAX_EXCLUDED_ACCOUNTS) {
            "whisper-server: the outbox exclusion must hold 1..$MAX_EXCLUDED_ACCOUNTS account ids, was ${accountIds.size}"
        }
        return db.transaction<List<SealedOutboxRow>> { connection ->
            connection.prepareStatement(JobSql.outboxOldestExcluding(accountIds.size)).use { statement ->
                accountIds.forEachIndexed { index, id -> statement.setLong(index + 1, id) }
                statement.setInt(accountIds.size + 1, limit)
                statement.executeQuery().use { rows ->
                    val found = ArrayList<SealedOutboxRow>()
                    while (rows.next()) {
                        found.add(readRow(rows))
                    }
                    found
                }
            }
        }
    }

    /** Removes one row; true when a row was removed. */
    suspend fun delete(forwardId: String): Boolean =
        db.transaction<Boolean> { connection ->
            connection.prepareStatement(JobSql.DELETE_OUTBOX).use { statement ->
                statement.setString(1, forwardId)
                statement.executeUpdate() > 0
            }
        }

    /** Counts one more delivery attempt for the row and returns the new count; null when there is no such row. */
    suspend fun recordAttempt(forwardId: String): Int? =
        db.transaction<Int?> { connection ->
            val updated = connection.prepareStatement(JobSql.NEXT_OUTBOX_ATTEMPT).use { statement ->
                statement.setString(1, forwardId)
                statement.executeUpdate()
            }
            if (updated == 0) {
                null
            } else {
                connection.prepareStatement(JobSql.SELECT_OUTBOX_ATTEMPTS).use { statement ->
                    statement.setString(1, forwardId)
                    statement.executeQuery().use { rows ->
                        check(rows.next()) { "whisper-server: the outbox attempt count could not be read" }
                        rows.getInt(1)
                    }
                }
            }
        }

    /** Removes every row created at or before [cutoffMs]; returns how many. */
    suspend fun deleteOlderThan(cutoffMs: Long): Int =
        db.transaction<Int> { connection ->
            connection.prepareStatement(JobSql.DELETE_OUTBOX_OLDER).use { statement ->
                statement.setLong(1, cutoffMs)
                statement.executeUpdate()
            }
        }

    suspend fun count(): Int =
        db.transaction<Int> { connection ->
            connection.prepareStatement(JobSql.COUNT_OUTBOX).use { statement ->
                statement.executeQuery().use { rows ->
                    check(rows.next()) { "whisper-server: the outbox count could not be read" }
                    rows.getInt(1)
                }
            }
        }

    // Rebuilding the copy re-checks the copy rules, so a row that breaks them throws here.
    private fun readRow(rows: ResultSet): SealedOutboxRow {
        val copy = SealedCopy(rows.getString(1), rows.getLong(2), rows.getString(3))
        return SealedOutboxRow(copy, rows.getLong(4), rows.getInt(5))
    }

    internal companion object {
        // The cap on outbox rows (ADR-060): at this many held rows a completed job still
        // finishes but writes no sealed copy, and the refusal is counted. Module-internal
        // so JobStore can read it inside its transaction: the count and the insert share one
        // BEGIN IMMEDIATE transaction, so no number of writers can pass the cap together.
        const val MAX_OUTBOX_ROWS: Int = 10_000

        private const val MAX_READ_LIMIT: Int = 1000

        // SQLite's default ceiling on host parameters is 999; 64 leaves an enormous margin and
        // is above the largest exclusion set a capped pass can meet (4 reads x 10 rows).
        private const val MAX_EXCLUDED_ACCOUNTS: Int = 64
    }
}
