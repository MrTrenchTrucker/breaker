package dev.breaker.dictation.sync

import java.util.ArrayList

/**
 * [SyncQueueDatabase] on [DesktopSqlite]: a JVM twin of `SqliteSyncQueueDatabase`, the Android adapter.
 *
 * It exists so the queue's rules can be run down to real SQL, which the in-memory double cannot do. It is
 * not the adapter, and it does not run the adapter's code.
 *
 * **Taken from [SyncQueueSql], as the adapter takes them.** Every statement here is a [SyncQueueSql]
 * constant the adapter names too. This class has no SQL text of its own. The order in which [insertIfAbsent]
 * binds its values is typed out here again, and the real-SQLite tests would show a twin that drifted from
 * the statement. A source is stored and read as the text it is given.
 *
 * **Modelled, and not checked against Android.** The transaction switches autocommit off and back on, where
 * the adapter uses `beginTransaction` and `endTransaction`. The row mapping reads the driver's values, not an
 * Android `Cursor`. A transaction inside a transaction joins the outer one.
 */
internal class JdbcSyncQueueDatabase(private val sqlite: DesktopSqlite) : SyncQueueDatabase {

    override fun insertIfAbsent(
        clientId: String,
        text: String,
        source: String,
        model: String,
        durationMs: Long,
        createdAtMs: Long,
        kind: String,
    ): Boolean =
        sqlite.exec(
            SyncQueueSql.INSERT_IF_ABSENT,
            clientId,
            text,
            source,
            model,
            durationMs,
            createdAtMs,
            kind,
        ) > 0

    override fun insertDeleteIfAbsent(clientId: String): Boolean =
        sqlite.exec(
            SyncQueueSql.INSERT_IF_ABSENT,
            clientId,
            "",
            "local",
            "",
            0L,
            0L,
            SyncQueueSql.KIND_DELETE,
        ) > 0

    override fun head(): QueueEntry? =
        sqlite.query(SyncQueueSql.SELECT_HEAD).firstOrNull()?.let(::toEntry)

    override fun nextAfter(seq: Long): QueueEntry? =
        sqlite.query(SyncQueueSql.SELECT_NEXT_AFTER, seq.toString()).firstOrNull()?.let(::toEntry)

    override fun tailSeq(): Long =
        sqlite.query(SyncQueueSql.SELECT_TAIL_SEQ).single()[0] as Long

    override fun remove(clientId: String): Boolean = sqlite.exec(SyncQueueSql.DELETE_BY_CLIENT_ID, clientId) > 0

    override fun removeSeq(seq: Long): Boolean = sqlite.exec(SyncQueueSql.DELETE_BY_SEQ, seq.toString()) > 0

    override fun clearAll() {
        SyncQueueSql.CLEAR_ALL_STATEMENTS.forEach { sqlite.exec(it) }
    }

    override fun markPendingSave(clientId: String, runToken: Long): Boolean =
        sqlite.exec(SyncQueueSql.MARK_PENDING_SAVE, clientId, System.currentTimeMillis(), runToken) > 0

    override fun clearPendingSave(clientId: String): Boolean =
        sqlite.exec(SyncQueueSql.CLEAR_PENDING_SAVE, clientId) > 0

    override fun pendingSaveIds(limit: Int, after: String?): List<PendingSaveMarker> =
        when (after) {
            null -> sqlite.query(SyncQueueSql.SELECT_PENDING_SAVE_PAGE, limit.toString()).map {
                PendingSaveMarker(it[0] as String, it[1] as Long)
            }
            else -> sqlite.query(SyncQueueSql.SELECT_PENDING_SAVE_PAGE_AFTER, after, limit.toString()).map {
                PendingSaveMarker(it[0] as String, it[1] as Long)
            }
        }

    override fun markResave(clientId: String): Boolean =
        sqlite.exec(SyncQueueSql.MARK_PENDING_RESAVE, clientId) > 0

    override fun takeResave(clientId: String): Boolean =
        sqlite.exec(SyncQueueSql.TAKE_PENDING_RESAVE, clientId) > 0

    override fun clearResave(clientId: String): Boolean =
        sqlite.exec(SyncQueueSql.CLEAR_PENDING_RESAVE, clientId) > 0

    /** Drop EVERY queue row of [clientId] (save, delete row, parked mark) and its resave
     * mark, WITHOUT inserting a delete row. The queue statement has no kind filter. */
    override fun dropQueuedSave(clientId: String) {
        transaction {
            remove(clientId)
            clearResave(clientId)
        }
    }

    override fun count(): Int = (sqlite.query(SyncQueueSql.COUNT_QUEUE).single()[0] as Long).toInt()

    override fun parkedCount(): Int = (sqlite.query(SyncQueueSql.COUNT_PARKED).single()[0] as Long).toInt()

    override fun parkRow(clientId: String, reason: String): Boolean =
        sqlite.exec(SyncQueueSql.PARK_ROW, reason, clientId) > 0

    override fun saveRows(): List<SaveRow> =
        sqlite.query(SyncQueueSql.SELECT_SAVE_ROWS).map { SaveRow(it[0] as String, it[1] as? String) }

    override fun unparkRow(clientId: String): Boolean = sqlite.exec(SyncQueueSql.UNPARK_ROW, clientId) > 0

    override fun resaveRow(clientId: String, text: String, source: String, model: String, durationMs: Long, createdAtMs: Long): Boolean =
        sqlite.exec(SyncQueueSql.RESAVE_ROW, text, source, model, durationMs, createdAtMs, clientId) > 0

    override fun replaceQueuedDeleteWithSave(
        clientId: String,
        text: String,
        source: String,
        model: String,
        durationMs: Long,
        createdAtMs: Long,
    ): Boolean = sqlite.exec(
        SyncQueueSql.REPLACE_QUEUED_DELETE_WITH_SAVE,
        text, source, model, durationMs, createdAtMs, clientId,
    ) > 0

    override fun parkedReason(clientId: String): String? =
        sqlite.query(SyncQueueSql.PARKED_REASON, clientId).firstOrNull()?.get(0) as? String

    /** True when a row with [clientId] is in the queue table. Parked rows count. */
    override fun isQueued(clientId: String): Boolean =
        sqlite.query(SyncQueueSql.IS_QUEUED, clientId).firstOrNull() != null

    /** True when a delete of [clientId] is queued; a save of the same id is not. */
    override fun isDeleteQueued(clientId: String): Boolean =
        sqlite.query(SyncQueueSql.IS_DELETE_QUEUED, clientId).firstOrNull() != null

    /** The client ids of every queue row, parked or not, oldest first (by seq). */
    override fun queuedIds(): List<String> =
        sqlite.query(SyncQueueSql.SELECT_QUEUED_IDS).map { it[0] as String }

    /** The stored cursor text, or null when there is none; it is returned as stored. */
    override fun pullCursor(): String? =
        sqlite.query(SyncQueueSql.SELECT_PULL_CURSOR).firstOrNull()?.get(0) as? String

    /** Stores the cursor text on the one row, replacing the one that is there. */
    override fun savePullCursor(cursor: String) {
        sqlite.exec(SyncQueueSql.SAVE_PULL_CURSOR, cursor)
    }

    /** Removes the cursor row, or none when there is none; the queue is never touched. */
    override fun clearPullCursor() {
        sqlite.exec(SyncQueueSql.CLEAR_PULL_CURSOR)
    }

    override fun <T> transaction(block: () -> T): T {
        val connection = sqlite.connection
        if (!connection.autoCommit) return block() // nesting joins the outer transaction
        connection.autoCommit = false
        try {
            val result = block()
            connection.commit()
            return result
        } catch (failure: Throwable) {
            connection.rollback()
            throw failure
        } finally {
            connection.autoCommit = true
        }
    }

    override fun close() = sqlite.close()

    private fun toEntry(row: List<Any?>): QueueEntry =
        QueueEntry(
            seq = row[0] as Long,
            clientId = row[1] as String,
            text = row[2] as String,
            source = row[3] as String,
            model = row[4] as String,
            durationMs = row[5] as Long,
            createdAtMs = row[6] as Long,
            kind = row[7] as String,
        )
}

/** The most entries a test helper will take from a queue before it gives up and fails. */
internal const val MAX_DRAIN_STEPS = 50

/**
 * Takes every entry off this queue, oldest first, and returns their client ids in the order taken. It stops
 * after [MAX_DRAIN_STEPS] entries and fails, so a queue that never empties fails the test and cannot hang it.
 */
internal fun SyncQueueDatabase.drainQueuedIds(): List<String> {
    val ids = ArrayList<String>()
    for (step in 0 until MAX_DRAIN_STEPS) {
        val entry = head() ?: return ids
        val id = entry.clientId
        if (!remove(id)) {
            throw AssertionError("android_sync: head returned $id but remove of it found no row")
        }
        ids.add(id)
    }
    throw AssertionError("android_sync: the queue still had entries after $MAX_DRAIN_STEPS removals")
}
