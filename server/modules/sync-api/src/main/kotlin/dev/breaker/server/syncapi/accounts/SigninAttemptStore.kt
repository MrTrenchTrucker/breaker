package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.SqliteDatabase
import java.sql.Connection
import java.time.Clock

/**
 * Counts wrong passwords in signin_attempts. A wrong try bumps the name row (address key
 * [NAME_KEY], limit [NAME_LIMIT]) and, when the address key is usable, the pair row for
 * (name, address key) with limit [PAIR_LIMIT].
 */
internal class SigninAttemptStore(
    private val db: SqliteDatabase,
    private val clock: Clock,
    private val maxRows: Int = DEFAULT_MAX_ROWS,
) {
    // Fifteen minutes in milliseconds.
    companion object {
        const val LOCK_WAIT_MS: Long = 15 * 60 * 1000
        const val DEFAULT_MAX_ROWS: Int = 10_000
        const val PAIR_LIMIT: Long = 5L
        const val NAME_LIMIT: Long = 20L
        const val NAME_KEY: String = ""
        const val MAX_ADDRESS_KEY_LENGTH: Int = 64
    }

    // Records one wrong try for [foldedUsername] in one transaction: the name row is bumped
    // with NAME_LIMIT, then the pair row for [addressKey] with PAIR_LIMIT when the key is usable.
    // An unusable key (null, blank, or longer than MAX_ADDRESS_KEY_LENGTH) bumps the name row only.
    suspend fun recordWrong(foldedUsername: String, addressKey: String? = null) {
        val nowMs = clock.millis()
        val pairKey = usableKey(addressKey)
        db.transaction<Unit> { connection ->
            bump(connection, nowMs, foldedUsername, NAME_KEY, NAME_LIMIT)
            if (pairKey != null) {
                bump(connection, nowMs, foldedUsername, pairKey, PAIR_LIMIT)
            }
        }
    }

    // Bumps one row by one wrong try, with the rule of the single-row store:
    //   1. A row locked now (locked_until_ms in the future) changes nothing. Do not even write.
    //   2. An expired lock (locked_until_ms > 0 and not in the future) restarts the count at 1.
    //   3. A row with locked_until_ms == 0 whose last_attempt_ms is more than one wait period
    //      before now counts as zero: the count restarts at 1.
    // Otherwise wrong_count increments by one; when it reaches [limit], locked_until_ms is set
    // to now + LOCK_WAIT_MS.
    // A row that does not exist yet is made after the row cap (see makeRoom); when that cap
    // refuses, this row is skipped and nothing throws. The delete-then-insert replaces the row
    // inside the caller's transaction, so the row never briefly disappears.
    private fun bump(connection: Connection, nowMs: Long, foldedUsername: String, key: String, limit: Long) {
        val existing = readRow(connection, foldedUsername, key)
        val next: AttemptInfo
        if (existing == null) {
            if (!makeRoom(connection, nowMs, foldedUsername)) return
            next = AttemptInfo(1L, 0L, nowMs)
        } else {
            if (existing.lockedUntilMs > nowMs) return
            next = if (existing.lockedUntilMs > 0 || existing.lastAttemptMs + LOCK_WAIT_MS < nowMs) {
                AttemptInfo(1L, 0L, nowMs)
            } else {
                val bumped = existing.wrongCount + 1L
                AttemptInfo(bumped, if (bumped == limit) nowMs + LOCK_WAIT_MS else 0L, nowMs)
            }
        }
        deleteRow(connection, foldedUsername, key)
        connection.prepareStatement(
            "INSERT INTO signin_attempts (username_lower, address_key, wrong_count, locked_until_ms, last_attempt_ms) VALUES (?, ?, ?, ?, ?)",
        ).use { statement ->
            statement.setString(1, foldedUsername)
            statement.setString(2, key)
            statement.setLong(3, next.wrongCount)
            statement.setLong(4, next.lockedUntilMs)
            statement.setLong(5, next.lastAttemptMs)
            statement.executeUpdate()
        }
    }

    // Row cap for a new row made for [foldedUsername]. When the table holds maxRows rows or more,
    // the unlocked row with the smallest last_attempt_ms is evicted, but never a row of the same
    // name: that row may be the one this try has just written. Returns false when no row may be
    // evicted: the new row is then not inserted and nothing throws.
    private fun makeRoom(connection: Connection, nowMs: Long, foldedUsername: String): Boolean {
        val rowCount = connection.prepareStatement(
            "SELECT count(*) FROM signin_attempts",
        ).use { statement ->
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.getLong(1) else 0L
            }
        }
        if (rowCount < maxRows) return true
        val evictable = connection.prepareStatement(
            "SELECT count(*) FROM signin_attempts WHERE locked_until_ms <= ? AND username_lower <> ?",
        ).use { statement ->
            statement.setLong(1, nowMs)
            statement.setString(2, foldedUsername)
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.getLong(1) else 0L
            }
        }
        if (evictable == 0L) return false
        connection.prepareStatement(
            "DELETE FROM signin_attempts WHERE rowid = (" +
                "SELECT rowid FROM signin_attempts " +
                "WHERE locked_until_ms <= ? AND username_lower <> ? ORDER BY last_attempt_ms ASC LIMIT 1)",
        ).use { statement ->
            statement.setLong(1, nowMs)
            statement.setString(2, foldedUsername)
            statement.executeUpdate()
        }
        return true
    }

    // Deletes the name row and, when [addressKey] is usable, that pair row. Other addresses'
    // pair rows stay. Used on a right password.
    suspend fun clearRight(foldedName: String, addressKey: String?) {
        val pairKey = usableKey(addressKey)
        db.transaction<Unit> { connection ->
            deleteRow(connection, foldedName, NAME_KEY)
            if (pairKey != null) {
                deleteRow(connection, foldedName, pairKey)
            }
        }
    }

    // Deletes ALL rows of [foldedName] (name row and every pair row): used on success, password change, admin reset.
    suspend fun clear(foldedName: String) {
        db.transaction<Unit> { connection -> clearOn(connection, foldedName) }
    }

    // The same delete on the caller's connection, so it can run inside the caller's own transaction.
    fun clearOn(connection: Connection, foldedName: String) {
        connection.prepareStatement("DELETE FROM signin_attempts WHERE username_lower = ?").use { statement ->
            statement.setString(1, foldedName)
            statement.executeUpdate()
        }
    }

    // Returns the count and lock of the pair row for [addressKey] when that key is usable, else of
    // the name row; null when that row does not exist. Read only, no rule applied.
    suspend fun attemptOf(foldedName: String, addressKey: String? = null): AttemptInfo? {
        val key = usableKey(addressKey) ?: NAME_KEY
        return db.transaction<AttemptInfo?> { connection -> readRow(connection, foldedName, key) }
    }

    /** The larger of the name row's and the pair row's locked_until_ms when that is greater than now,
     * else 0L. One read in its own transaction. */
    suspend fun lockedUntil(foldedName: String, addressKey: String? = null): Long {
        val pairKey = usableKey(addressKey)
        return db.transaction<Long> { connection ->
            val nowMs = clock.millis()
            val nameUntil = readRow(connection, foldedName, NAME_KEY)?.lockedUntilMs ?: 0L
            val pairUntil = pairKey?.let { readRow(connection, foldedName, it)?.lockedUntilMs } ?: 0L
            val until = maxOf(nameUntil, pairUntil)
            if (until > nowMs) until else 0L
        }
    }

    // Housekeeping: deletes the rows recordWrong and lockedUntil already treat as no row, and
    // returns how many it deleted. Two kinds, with the same strict edges as recordWrong:
    //   1. An expired lock: locked_until_ms > 0 and not after now (a lock that ends at exactly
    //      now is expired).
    //   2. A partial count with no wrong try for MORE than one wait period: locked_until_ms = 0
    //      and last_attempt_ms before now minus the wait (exactly one wait period is kept).
    // A row locked now is never deleted. The attempt-time rule decides; this only tidies up.
    suspend fun deleteStale(): Int {
        val nowMs = clock.millis()
        return db.transaction<Int> { connection ->
            connection.prepareStatement(
                "DELETE FROM signin_attempts WHERE (locked_until_ms > 0 AND locked_until_ms <= ?) " +
                    "OR (locked_until_ms = 0 AND last_attempt_ms < ?)",
            ).use { statement ->
                statement.setLong(1, nowMs)
                statement.setLong(2, nowMs - LOCK_WAIT_MS)
                statement.executeUpdate()
            }
        }
    }

    // The address key when it is usable (not null, not blank, at most MAX_ADDRESS_KEY_LENGTH
    // characters), else null: an unreadable address counts toward the name row only.
    private fun usableKey(addressKey: String?): String? =
        addressKey?.takeIf { it.isNotBlank() && it.length <= MAX_ADDRESS_KEY_LENGTH }

    private fun readRow(connection: Connection, foldedName: String, key: String): AttemptInfo? =
        connection.prepareStatement(
            "SELECT wrong_count, locked_until_ms, last_attempt_ms FROM signin_attempts WHERE username_lower = ? AND address_key = ?",
        ).use { statement ->
            statement.setString(1, foldedName)
            statement.setString(2, key)
            statement.executeQuery().use { rows ->
                if (rows.next()) {
                    AttemptInfo(rows.getLong(1), rows.getLong(2), rows.getLong(3))
                } else {
                    null
                }
            }
        }

    private fun deleteRow(connection: Connection, foldedName: String, key: String) {
        connection.prepareStatement(
            "DELETE FROM signin_attempts WHERE username_lower = ? AND address_key = ?",
        ).use { statement ->
            statement.setString(1, foldedName)
            statement.setString(2, key)
            statement.executeUpdate()
        }
    }

    /** A read-only snapshot of one attempts row. */
    data class AttemptInfo(
        val wrongCount: Long,
        val lockedUntilMs: Long,
        val lastAttemptMs: Long,
    )
}
