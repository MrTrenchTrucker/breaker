package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.Role
import dev.breaker.server.syncapi.tokens.TokenStore
import java.sql.Connection
import java.sql.SQLException

private const val UNFINISHED_PREFIX = "account_delete:"

/** What [AccountDeleteStore.begin] found. */
internal sealed interface BeginResult {
    data class Ready(val accountId: Long) : BeginResult
    data class Refused(val outcome: DeleteOutcome) : BeginResult
}

private data class Target(val id: Long, val role: String)

/**
 * The database side of deleting an account. Each check stands in the same transaction as the change it
 * allows, so a role that moves in between cannot slip past it.
 */
internal class AccountDeleteStore(accountStore: AccountStore, private val tokenStore: TokenStore) {
    private val db = accountStore.db
    private val attempts = accountStore.attempts

    /**
     * Ends every session, agent token and sign-in code of the account, only when it may be deleted. With
     * [signOut] false it only makes the checks and changes nothing.
     */
    suspend fun begin(
        foldedName: String,
        callerAccountId: Long,
        trainingRefuses: Boolean,
        signOut: Boolean = true,
    ): BeginResult =
        db.transaction<BeginResult> { connection ->
            if (!isAdminAccount(connection, callerAccountId)) return@transaction BeginResult.Refused(DeleteOutcome.NotAdmin)
            val target = targetOf(connection, foldedName)
            when {
                target == null -> BeginResult.Refused(DeleteOutcome.NotFound)
                target.id == callerAccountId -> BeginResult.Refused(DeleteOutcome.OwnAccount)
                target.role == Role.ADMIN.dbValue -> BeginResult.Refused(DeleteOutcome.IsAdmin)
                trainingRefuses -> BeginResult.Refused(DeleteOutcome.TrainingOff)
                else -> {
                    if (!signOut) return@transaction BeginResult.Ready(target.id)
                    tokenStore.revokeAllForAccountOn(connection, target.id)
                    BeginResult.Ready(target.id)
                }
            }
        }

    /**
     * Deletes the account row and all that hangs on it, and notes that the server parts still have to be
     * told. Returns null when done, else why nothing is deleted.
     */
    suspend fun delete(foldedName: String, accountId: Long, callerAccountId: Long): DeleteOutcome? =
        db.transaction<DeleteOutcome?> { connection ->
            if (!isAdminAccount(connection, callerAccountId)) return@transaction DeleteOutcome.NotAdmin
            val target = targetOf(connection, foldedName)
            if (target == null || target.id != accountId) return@transaction DeleteOutcome.NotFound
            if (target.role == Role.ADMIN.dbValue) return@transaction DeleteOutcome.IsAdmin
            // These two tables name the account without a foreign key, so no cascade reaches them.
            attempts.clearOn(connection, foldedName)
            deleteCounters(connection, accountId)
            connection.prepareStatement("INSERT OR REPLACE INTO server_settings (setting_key, int_value) VALUES (?, 1)")
                .use { statement ->
                    statement.setString(1, UNFINISHED_PREFIX + accountId)
                    statement.executeUpdate()
                }
            connection.prepareStatement("DELETE FROM accounts WHERE id = ?").use { statement ->
                statement.setLong(1, accountId)
                statement.executeUpdate()
            }
            null
        }

    /** The ids of deleted accounts that a server part may still hold something of. */
    suspend fun unfinished(): List<Long> =
        db.transaction<List<Long>> { connection ->
            connection.prepareStatement("SELECT setting_key FROM server_settings WHERE setting_key GLOB ?").use { statement ->
                statement.setString(1, "$UNFINISHED_PREFIX*")
                statement.executeQuery().use { rows ->
                    val ids = mutableListOf<Long>()
                    while (rows.next()) {
                        rows.getString(1).removePrefix(UNFINISHED_PREFIX).toLongOrNull()?.let { ids.add(it) }
                    }
                    ids
                }
            }
        }

    /** Takes the note away, and once more the counters of the account: nothing of it stays behind the answer. */
    suspend fun finished(accountId: Long) {
        db.transaction<Unit> { connection ->
            deleteCounters(connection, accountId)
            connection.prepareStatement("DELETE FROM server_settings WHERE setting_key = ?").use { statement ->
                statement.setString(1, UNFINISHED_PREFIX + accountId)
                statement.executeUpdate()
            }
        }
    }

    /** False when old copies of deleted rows may still be readable in the write-ahead log. */
    suspend fun emptyLog(): Boolean =
        try {
            db.truncateLog()
        } catch (_: SQLException) {
            false
        }

    private fun deleteCounters(connection: Connection, accountId: Long) {
        connection.prepareStatement("DELETE FROM rate_limit_counters WHERE address = ?").use { statement ->
            statement.setString(1, RateLimitCounterStore.ACCOUNT_PREFIX + accountId)
            statement.executeUpdate()
        }
    }

    private fun isAdminAccount(connection: Connection, accountId: Long): Boolean =
        connection.prepareStatement("SELECT 1 FROM accounts WHERE id = ? AND role = ?").use { statement ->
            statement.setLong(1, accountId)
            statement.setString(2, Role.ADMIN.dbValue)
            statement.executeQuery().use { it.next() }
        }

    private fun targetOf(connection: Connection, foldedName: String): Target? =
        connection.prepareStatement("SELECT id, role FROM accounts WHERE username_lower = ?").use { statement ->
            statement.setString(1, foldedName)
            statement.executeQuery().use { rows ->
                if (rows.next()) Target(rows.getLong(1), rows.getString(2)) else null
            }
        }
}
