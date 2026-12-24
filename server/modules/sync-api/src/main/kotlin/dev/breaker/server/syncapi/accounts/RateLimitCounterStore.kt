package dev.breaker.server.syncapi.accounts

import dev.breaker.server.syncapi.db.SqliteDatabase
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import java.sql.Connection
import java.time.Clock

/** The result of checking one address against one fixed-window limit. */
internal sealed class RateLimitResult {
    /** Allowed: the address is counted in its window and the request may proceed. */
    object Allowed : RateLimitResult()
    /** Refused: the address is over its cap in the current window. */
    data class Refused(val retryAfterSeconds: Int) : RateLimitResult()
}

/**
 * Persisted per-(route, address) fixed-window counters.
 *
 * One row per (route, address). The global backstop shares the same table under
 * address "*". Fixed [WINDOW_MS] window starting at the first counted request of
 * the key; once [cap] requests are counted inside the window the next is refused.
 * A refused request is not added to the count and does not move the window start.
 * When [WINDOW_MS] have passed since the window start the next request opens a
 * new window with count 1.
 * A window that starts later than the clock (the clock stepped back) is opened anew the same way.
 *
 * Windows older than a minute are dropped by the sweep so the table cannot grow
 * with traffic (see runRateLimitCounterSweep).
 *
 * Row cap [DEFAULT_MAX_ROWS]. A full table first drops every row that is not live, then evicts the one oldest row
 * that is not a global row, so a new key is always counted and never refused; a global row is never evicted.
 *
 * A key of one account ([ACCOUNT_PREFIX] and the account id) is written only while that account exists, so a request
 * that was under way when the account was deleted leaves no row behind.
 *
 * All of one transaction on the single database lane. The clock is injected:
 * tests pass their own fake [Clock] and never sleep.
 *
 * Source for the numbers: ADR-041
 * (register 10/60s + global 120/60s; salt 60/60s + global 1200/60s; fixed 60 s window).
 */
internal class RateLimitCounterStore(
    private val db: SqliteDatabase,
    private val clock: Clock,
    private val maxRows: Int = DEFAULT_MAX_ROWS,
    trustedProxies: TrustedProxies = TrustedProxies.empty,
    // The seam for the source address: by default the socket peer, or the client the X-Forwarded-For header names
    // when the peer is a listed proxy (xffKey). A test passes its own to play several callers.
    private val peerOf: (ApplicationCall) -> String = { call ->
        xffKey(call.request.local.remoteAddress, forwardedFor(call), trustedProxies)
    },
) {
    companion object {
        // One fixed 60 000 ms window for every limit.
        const val WINDOW_MS: Long = 60_000
        const val DEFAULT_MAX_ROWS: Int = 10_000
        // The marker address under which the global backstop counter lives.
        const val GLOBAL_ADDRESS: String = "*"
        // The start of the address of a counter that belongs to one account.
        const val ACCOUNT_PREFIX: String = "acct:"
    }

    /**
     * The source address of [call]: the socket peer, or the client a listed proxy forwarded for (see [xffKey]).
     * With [byNetwork] an IPv6 address is counted as its /64 network (see [networkKey]); the other routes leave it false.
     */
    internal fun peerAddress(call: ApplicationCall, byNetwork: Boolean = false): String {
        val key = peerOf(call)
        return if (byNetwork) networkKey(key) else key
    }

    /** One check of the single key ([route], [address]) against [cap]: counts it, or refuses it. */
    suspend fun check(route: String, address: String, cap: Int): RateLimitResult =
        attempt(route, listOf(Key(address, cap)))

    /**
     * One transaction that reads the per-address row and the global backstop row, refuses if either cap
     * would be exceeded, and otherwise counts both. A refused request never touches any counter.
     */
    internal suspend fun checkPair(route: String, address: String, perAddressCap: Int, globalCap: Int): RateLimitResult =
        attempt(route, listOf(Key(address, perAddressCap), Key(GLOBAL_ADDRESS, globalCap)).distinctBy { it.address })

    /** Read-only: returns Refused if either the per-address or the global counter is over its cap, without counting anything. */
    suspend fun peekOverCap(route: String, address: String, perAddressCap: Int, globalCap: Int): RateLimitResult.Refused? {
        val nowMs = clock.millis()
        return db.transaction<RateLimitResult.Refused?> { connection ->
            val addressRow = readRow(connection, route, address)
            val refused = checkCaps(nowMs, addressRow, perAddressCap)
            if (refused != null) return@transaction refused
            val globalRow = readRow(connection, route, GLOBAL_ADDRESS)
            return@transaction checkCaps(nowMs, globalRow, globalCap)
        }
    }

    /** Counts one failure for both the per-address key and the global backstop key. Does not check caps. */
    suspend fun countFailure(route: String, address: String) {
        val nowMs = clock.millis()
        db.transaction<Unit> { connection ->
            val addressRow = readRow(connection, route, address)
            writeOrUpdate(connection, route, address, addressRow, nowMs)
            val globalRow = readRow(connection, route, GLOBAL_ADDRESS)
            writeOrUpdate(connection, route, GLOBAL_ADDRESS, globalRow, nowMs)
        }
    }

    private class Key(val address: String, val cap: Int)

    private suspend fun attempt(route: String, keys: List<Key>): RateLimitResult {
        val nowMs = clock.millis()
        return db.transaction<RateLimitResult> { connection ->
            val rows = keys.map { readRow(connection, route, it.address) }
            for (index in keys.indices) {
                val refused = checkCaps(nowMs, rows[index], keys[index].cap)
                if (refused != null) return@transaction refused
            }
            for (index in keys.indices) {
                writeOrUpdate(connection, route, keys[index].address, rows[index], nowMs)
            }
            RateLimitResult.Allowed
        }
    }

    /**
     * Returns a Refused if [existing] would exceed [cap] in the current window,
     * else null. An absent or expired row never refuses.
     * A window that starts after [nowMs] (the clock stepped back) counts as expired.
     */
    private fun checkCaps(
        nowMs: Long,
        existing: Pair<Long, Long>?,
        cap: Int,
    ): RateLimitResult.Refused? {
        if (existing == null) return null
        val (count, windowStart) = existing
        if (nowMs < windowStart || nowMs - windowStart >= WINDOW_MS) return null // expired or clock stepped back, treat as absent
        if (count + 1 > cap.toLong()) {
            val timeLeftMs = WINDOW_MS - (nowMs - windowStart)
            val retryAfter = ((timeLeftMs + 999) / 1000).coerceAtLeast(1)
            return RateLimitResult.Refused(retryAfter.toInt())
        }
        return null
    }

    private fun readRow(connection: Connection, route: String, address: String): Pair<Long, Long>? =
        connection.prepareStatement(
            "SELECT count, window_start_ms FROM rate_limit_counters WHERE route = ? AND address = ?",
        ).use { statement ->
            statement.setString(1, route)
            statement.setString(2, address)
            statement.executeQuery().use { rows ->
                if (rows.next()) Pair(rows.getLong(1), rows.getLong(2)) else null
            }
        }

    private fun writeOrUpdate(
        connection: Connection,
        route: String,
        address: String,
        existing: Pair<Long, Long>?,
        nowMs: Long,
    ) {
        // Asked in the same transaction as the write, and before a full table would evict a row for it.
        if (address.startsWith(ACCOUNT_PREFIX) && !accountExists(connection, address.removePrefix(ACCOUNT_PREFIX))) return
        if (existing == null) {
            // Enforce the row cap before inserting a brand-new key.
            val rowCount = connection.prepareStatement("SELECT count(*) FROM rate_limit_counters").use { statement ->
                statement.executeQuery().use { rows ->
                    if (rows.next()) rows.getLong(1) else 0L
                }
            }
            if (rowCount >= maxRows && !makeRoom(connection, nowMs)) return // nothing can be freed: answer without counting
            connection.prepareStatement(
                "INSERT INTO rate_limit_counters (route, address, count, window_start_ms) VALUES (?, ?, 1, ?)",
            ).use { statement ->
                statement.setString(1, route)
                statement.setString(2, address)
                statement.setLong(3, nowMs)
                statement.executeUpdate()
            }
        } else {
            val (count, windowStart) = existing
            if (nowMs < windowStart || nowMs - windowStart >= WINDOW_MS) {
                connection.prepareStatement(
                    "UPDATE rate_limit_counters SET count = 1, window_start_ms = ? WHERE route = ? AND address = ?",
                ).use { statement ->
                    statement.setLong(1, nowMs)
                    statement.setString(2, route)
                    statement.setString(3, address)
                    statement.executeUpdate()
                }
            } else {
                connection.prepareStatement(
                    "UPDATE rate_limit_counters SET count = ? WHERE route = ? AND address = ?",
                ).use { statement ->
                    statement.setLong(1, count + 1)
                    statement.setString(2, route)
                    statement.setString(3, address)
                    statement.executeUpdate()
                }
            }
        }
    }

    private fun accountExists(connection: Connection, accountId: String): Boolean =
        connection.prepareStatement("SELECT 1 FROM accounts WHERE id = ?").use { statement ->
            statement.setString(1, accountId)
            statement.executeQuery().use { it.next() }
        }

    /**
     * Frees one row for a new key when the table is full, in this transaction. First every row that is not live is
     * dropped: its window expired, or it started after the clock reading (the clock stepped back); global rows
     * (address "*") are never dropped here, because a caller of this transaction may already hold one. If the table is
     * still full, the one oldest row that is not a global row is evicted (ties go to the lower route and address). A
     * global row is never evicted. Returns true when the table now has room for the new key, false when it has none
     * (only global rows are left).
     */
    private fun makeRoom(connection: Connection, nowMs: Long): Boolean {
        connection.prepareStatement(
            "DELETE FROM rate_limit_counters WHERE address <> ? AND (window_start_ms <= ? OR window_start_ms > ?)",
        ).use { statement ->
            statement.setString(1, GLOBAL_ADDRESS)
            statement.setLong(2, nowMs - WINDOW_MS)
            statement.setLong(3, nowMs)
            statement.executeUpdate()
        }
        if (countRows(connection) < maxRows) return true
        val oldest: Pair<String, String> = connection.prepareStatement(
            "SELECT route, address FROM rate_limit_counters WHERE address <> ? ORDER BY window_start_ms ASC, route ASC, address ASC LIMIT 1",
        ).use { statement ->
            statement.setString(1, GLOBAL_ADDRESS)
            statement.executeQuery().use { rows ->
                if (rows.next()) Pair(rows.getString(1), rows.getString(2)) else null
            }
        } ?: return false
        connection.prepareStatement("DELETE FROM rate_limit_counters WHERE route = ? AND address = ?").use { statement ->
            statement.setString(1, oldest.first)
            statement.setString(2, oldest.second)
            statement.executeUpdate()
        }
        return countRows(connection) < maxRows
    }

    private fun countRows(connection: Connection): Long =
        connection.prepareStatement("SELECT count(*) FROM rate_limit_counters").use { statement ->
            statement.executeQuery().use { rows ->
                if (rows.next()) rows.getLong(1) else 0L
            }
        }

    /** Deletes counter rows whose fixed window has expired (older than WINDOW_MS). */
    internal suspend fun deleteStale() {
        val cutoff = clock.millis() - WINDOW_MS
        db.transaction<Unit> { connection ->
            connection.prepareStatement(
                "DELETE FROM rate_limit_counters WHERE window_start_ms <= ?",
            ).use { statement ->
                statement.setLong(1, cutoff)
                statement.executeUpdate()
            }
        }
    }
}

// Every X-Forwarded-For header line of the call, in order; empty when the header is absent.
private fun forwardedFor(call: ApplicationCall): List<String> =
    call.request.headers.getAll(HttpHeaders.XForwardedFor) ?: emptyList()
