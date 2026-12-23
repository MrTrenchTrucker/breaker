package dev.breaker.dictation.sync

/**
 * The module's SQL, as text.
 *
 * The statements live here, free of Android imports, so that a plain JVM test
 * can read them and run them on a real SQLite. [SqliteSyncQueueDatabase] uses
 * these constants and spells no SQL of its own.
 */
internal object SyncQueueSql {

    const val TABLE_QUEUE: String = "sync_queue"

    /** The cursor table, in the same file as the queue. */
    const val TABLE_PULL_CURSOR: String = "sync_pull_cursor"

    /** The pending-save marker table: one row per stuck save, never text. `created_at` is
     * information only (the wall-clock when the marker was written); the walk never orders by it.
     * `run_token` is the process-start token the marker was stamped with and the walk compares
     * run tokens by equality: a backward wall-clock jump must not make a live marker look old. */
    const val TABLE_PENDING_SAVE: String = "pending_save"

    /** The pending-save marker table: one row per stuck save. `created_at` is information only;
     * `run_token` is the process-start token stamped at write time, compared by equality. */
    const val CREATE_PENDING_SAVE: String =
        "CREATE TABLE IF NOT EXISTS $TABLE_PENDING_SAVE (" +
            "client_id TEXT NOT NULL PRIMARY KEY, " +
            "created_at INTEGER NOT NULL, " +
            "run_token INTEGER NOT NULL" +
        ")"

    /** The pending-resave marker table: one row per id the phone re-saved after it deleted the id
     * itself. `client_id` alone: the mark is a flag, not a record, and it is consumed at the first
     * push attempt whatever its outcome. */
    const val TABLE_PENDING_RESAVE: String = "pending_resave"

    /** The pending-resave marker table: one row per id to resave, `client_id` alone. Created with
     * IF NOT EXISTS, so it touches no queue row and needs no ALTER migration. */
    const val CREATE_PENDING_RESAVE: String =
        "CREATE TABLE IF NOT EXISTS $TABLE_PENDING_RESAVE (client_id TEXT NOT NULL PRIMARY KEY)"

    /** Bumped only when a statement below changes in a way that needs a migration. Version 4 adds
     * the kind column to the queue. Version 3 added the cursor table. Version 5 adds the
     * pending_save marker table (created_at information only, run_token compared by equality).
     * Version 6 adds the pending_resave marker table (client_id alone). */
    const val SCHEMA_VERSION: Int = 6

    /** The name the database is opened under, inside the app-private directory. */
    const val DATABASE_NAME: String = "breaker_sync.db"

    /**
     * The queue table.
     *
     * `AUTOINCREMENT`: a seq is never reused after its row is removed, so a later
     * row can never take the place of an earlier one in the order.
     * `UNIQUE` on `client_id`: one row per transcription id.
     * `source` holds the wire text, "local" or "server". The queue checks it
     * before it sends the row. `created_at` is the epoch millisecond at which the
     * transcription was made, in UTC.
     * `kind` is "save" or "delete": whether the row is a transcription to push or
     * a transcription id to delete. Existing rows are backfilled "save" by the
     * v3 to v4 migration; new rows get "save" from the default.
     */
    const val CREATE_QUEUE: String =
         "CREATE TABLE IF NOT EXISTS $TABLE_QUEUE (" +
             "seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
             "client_id TEXT NOT NULL UNIQUE, " +
             "text TEXT NOT NULL, " +
             "source TEXT NOT NULL, " +
             "model TEXT NOT NULL, " +
             "duration_ms INTEGER NOT NULL, " +
             "created_at INTEGER NOT NULL, " +
             "kind TEXT NOT NULL DEFAULT 'save', " +
             "parked_reason TEXT)"

    /** The kind of a queue row: "save" (a transcription to push) or "delete" (an id to delete). */
    const val KIND_SAVE: String = "save"
    const val KIND_DELETE: String = "delete"

    /**
     * The cursor table: one row at most, enforced by the CHECK on id, and no
     * AUTOINCREMENT, so the cursor row never takes a seq. The row holds the
     * cursor of the last complete pull, stored as the text it was given.
     */
    const val CREATE_PULL_CURSOR: String =
        "CREATE TABLE IF NOT EXISTS $TABLE_PULL_CURSOR (" +
            "id INTEGER PRIMARY KEY CHECK (id = 1), " +
            "next_cursor TEXT NOT NULL)"

    /** Every statement that creates the schema, in the order it runs. */
    val CREATE_ALL: List<String> =
        listOf(CREATE_QUEUE, CREATE_PULL_CURSOR, CREATE_PENDING_SAVE, CREATE_PENDING_RESAVE)

    /** The columns of a queue row, in the order the SELECT statements return them. */
    const val QUEUE_COLUMNS: String = "seq, client_id, text, source, model, duration_ms, created_at, kind"

    /**
     * `INSERT OR IGNORE`: with the `UNIQUE` client id, the same id queued twice
     * leaves the first copy and drops the second. The bind order is client_id,
     * text, source, model, duration_ms, created_at, kind. seq is assigned by the
     * table. A save insert passes [KIND_SAVE]; a delete insert passes [KIND_DELETE].
     */
    const val INSERT_IF_ABSENT: String =
        "INSERT OR IGNORE INTO $TABLE_QUEUE " +
            "(client_id, text, source, model, duration_ms, created_at, kind) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?)"

    /**
     * Resave a parked row: clear its parked reason and refresh its values, keeping
     * its seq so it stays in drain order and goes through the normal drain again.
     * A row that is not parked is left unchanged (no row matches, so nothing is updated).
     * The bind order is text, source, model, duration_ms, created_at, client_id.
     */
    const val RESAVE_ROW: String =
        "UPDATE $TABLE_QUEUE " +
            "SET parked_reason = NULL, text = ?, source = ?, model = ?, duration_ms = ?, created_at = ? " +
            "WHERE client_id = ? AND parked_reason IS NOT NULL"

    /**
     * The oldest row by seq that is not parked, so the queue drains in the order it was filled.
     * Parked rows are skipped: they are never the head and never retried.
     * It is not ordered by `created_at`, which can go backwards.
     */
    const val SELECT_HEAD: String =
        "SELECT $QUEUE_COLUMNS FROM $TABLE_QUEUE WHERE parked_reason IS NULL ORDER BY seq ASC LIMIT 1"

    /**
     * The oldest row whose seq is greater than the bound seq that is not parked, or none. The drain
     * walks the queue with it, so a parked row stays where it is and the walk moves on past it.
     * The one bind is the seq of the row just handled, passed as text because the Android rawQuery
     * takes only strings. The CAST states that the comparison is numeric (9 < 10); the INTEGER
     * column already compares a bound text value numerically, so the CAST is explicit rather than
     * needed. Parked rows are skipped.
     */
    const val SELECT_NEXT_AFTER: String =
        "SELECT $QUEUE_COLUMNS FROM $TABLE_QUEUE " +
        "WHERE seq > CAST(? AS INTEGER) AND parked_reason IS NULL " +
        "ORDER BY seq ASC LIMIT 1"

    /**
     * The highest seq queued now, or 0 when the queue is empty. A drain reads it
     * once, after the probe answers and before its first row, and walks only the
     * rows at or below it. Parked rows are still counted: the bound is about
     * ordering, not about what may be sent.
     */
    const val SELECT_TAIL_SEQ: String = "SELECT COALESCE(MAX(seq), 0) FROM $TABLE_QUEUE"

    /**
     * Removes the one row queued under a client id, or none when there is none.
     * Unfiltered: removes parked rows too.
     */
    const val DELETE_BY_CLIENT_ID: String = "DELETE FROM $TABLE_QUEUE WHERE client_id = ?"

    /** Removes the one row with [seq], bound as text because the Android rawQuery takes only strings,
     * like the nextAfter bind. True when a row was removed. */
    const val DELETE_BY_SEQ: String = "DELETE FROM $TABLE_QUEUE WHERE seq = ?"

    /** Replaces a queued DELETE of [client_id] with a save: kind, text, source, model, duration_ms,
     * created_at. The row keeps its seq. Parked rows are never matched: a parked row's kind is 'save',
     * so its parked_reason is untouched and it stays parked. */
    const val REPLACE_QUEUED_DELETE_WITH_SAVE: String =
        "UPDATE $TABLE_QUEUE " +
            "SET kind = 'save', text = ?, source = ?, model = ?, duration_ms = ?, created_at = ? " +
            "WHERE client_id = ? AND kind = 'delete'"

    /** True when a row with [client_id] and kind 'delete' exists. One bind at index 1. */
    const val IS_DELETE_QUEUED: String = "SELECT 1 FROM $TABLE_QUEUE WHERE client_id = ? AND kind = 'delete' LIMIT 1"

    /** How many rows are queued and not parked, waiting to be sent. Parked rows are excluded. */
    const val COUNT_QUEUE: String = "SELECT COUNT(*) FROM $TABLE_QUEUE WHERE parked_reason IS NULL"

    /** How many rows are parked (marked as permanently refused). */
    const val COUNT_PARKED: String = "SELECT COUNT(*) FROM $TABLE_QUEUE WHERE parked_reason IS NOT NULL"

    /** Migration from schema version 1 to 2: adds the parked_reason column to the queue table. */
    const val MIGRATE_V1_TO_V2: String = "ALTER TABLE $TABLE_QUEUE ADD COLUMN parked_reason TEXT"

    /**
     * Migration from schema version 2 to 3: adds the cursor table. It is the
     * same CREATE TABLE IF NOT EXISTS text, so it cannot touch a queue row and
     * running it twice is harmless.
     */
    const val MIGRATE_V2_TO_V3: String = CREATE_PULL_CURSOR

    /**
     * Migration from schema version 3 to 4: adds the kind column to the queue.
     * Existing rows are backfilled with the default 'save'. Running it twice would
     * fail on a duplicate column, so onUpgrade only ever runs it once per store.
     */
    const val MIGRATE_V3_TO_V4: String = "ALTER TABLE $TABLE_QUEUE ADD COLUMN kind TEXT NOT NULL DEFAULT 'save'"

    /** Marks the row queued under [client_id] as parked, storing [reason]. */
    const val PARK_ROW: String = "UPDATE $TABLE_QUEUE SET parked_reason = ? WHERE client_id = ?"

    /** Clears the parked reason of the row under [client_id]; a live row does not match. One bind at index 1. */
    const val UNPARK_ROW: String =
        "UPDATE $TABLE_QUEUE SET parked_reason = NULL WHERE client_id = ? AND parked_reason IS NOT NULL"

    /** The client id and the parked reason (null for a live row) of every save, oldest first (by seq). */
    const val SELECT_SAVE_ROWS: String =
        "SELECT client_id, parked_reason FROM $TABLE_QUEUE WHERE kind = 'save' ORDER BY seq"

    /** Reads the parked reason text of the row queued under [client_id], or null when it is not parked. */
    const val PARKED_REASON: String = "SELECT parked_reason FROM $TABLE_QUEUE WHERE client_id = ?"

    /** True when a row with [client_id] is in the queue table; parked rows count
     * (no WHERE filter). One bind at index 1. */
    const val IS_QUEUED: String = "SELECT 1 FROM $TABLE_QUEUE WHERE client_id = ?"

    /** The client ids of every queue row, parked or not, oldest first (by seq).
     * No text read, nothing changed. */
    const val SELECT_QUEUED_IDS: String = "SELECT client_id FROM $TABLE_QUEUE ORDER BY seq"

    /**
     * Reads the stored cursor text of the one cursor row, or no row when there is none.
     * The text is returned as stored: it is opaque and never parsed here.
     */
    const val SELECT_PULL_CURSOR: String = "SELECT next_cursor FROM $TABLE_PULL_CURSOR WHERE id = 1"

    /**
     * Stores the cursor text, replacing the row that is there. One bind: the text.
     * The id is fixed at 1, so a second save never adds a second row.
     */
    const val SAVE_PULL_CURSOR: String =
        "INSERT OR REPLACE INTO $TABLE_PULL_CURSOR (id, next_cursor) VALUES (1, ?)"

    /**
     * Removes the cursor row, or none when there is none. It touches the cursor table
     * only, never the queue table.
     */
    const val CLEAR_PULL_CURSOR: String = "DELETE FROM $TABLE_PULL_CURSOR"

    /** Removes every row from the queue table, parked or not. */
    const val DELETE_ALL_QUEUE: String = "DELETE FROM $TABLE_QUEUE"

    /** Writes a marker for [client_id] stamped with [run_token] (insert-if-absent). The bind
     * order is client_id, created_at, run_token. `created_at` is information only. */
    const val MARK_PENDING_SAVE: String =
        "INSERT OR IGNORE INTO $TABLE_PENDING_SAVE (client_id, created_at, run_token) VALUES (?, ?, ?)"

    /** Removes the marker for [client_id], or none when there is none. One bind at index 1. */
    const val CLEAR_PENDING_SAVE: String = "DELETE FROM $TABLE_PENDING_SAVE WHERE client_id = ?"

    /** Marks [client_id] as needing a resave (insert-if-absent). One bind: the client id. */
    const val MARK_PENDING_RESAVE: String =
        "INSERT OR IGNORE INTO $TABLE_PENDING_RESAVE (client_id) VALUES (?)"

    /** Removes the resave mark for [client_id] and reports whether one was there. One bind at index 1.
     * The drain consumes the mark here, at the first push attempt; a 409 park writes it again. */
    const val TAKE_PENDING_RESAVE: String = "DELETE FROM $TABLE_PENDING_RESAVE WHERE client_id = ?"

    /** Removes the resave mark for [client_id], or none when there is none. One bind at index 1.
     * A queued delete clears the mark here: the delete wins and a stale mark must not survive it. */
    const val CLEAR_PENDING_RESAVE: String = "DELETE FROM $TABLE_PENDING_RESAVE WHERE client_id = ?"

    /** Page 1 of the pending-save markers, oldest first (by client id), at most [limit].
     * Returns client_id and run_token so the walk can compare each marker's token with this
     * process's token by equality. One bind: the limit. */
    const val SELECT_PENDING_SAVE_PAGE: String =
        "SELECT client_id, run_token FROM $TABLE_PENDING_SAVE ORDER BY client_id LIMIT ?"

    /** The next page: markers above [after], oldest first, at most [limit]. Returns client_id
     * and run_token. Binds: after, limit. */
    const val SELECT_PENDING_SAVE_PAGE_AFTER: String =
        "SELECT client_id, run_token FROM $TABLE_PENDING_SAVE WHERE client_id > ? ORDER BY client_id LIMIT ?"

    /** Removes every row from the pending_save table. */
    const val DELETE_ALL_PENDING_SAVE: String = "DELETE FROM $TABLE_PENDING_SAVE"

    /** Removes every row from the pending_resave table. */
    const val DELETE_ALL_PENDING_RESAVE: String = "DELETE FROM $TABLE_PENDING_RESAVE"

    /** The ONE shared list of sign-out clear statements. BOTH implementations — SqliteSyncQueueDatabase
     * (the Android adapter) and JdbcSyncQueueDatabase (the JVM twin) — iterate this list in `clearAll`,
     * in this order, so neither holds clear SQL of its own and a statement added here clears in both.
     * Order: the queue first, then the pending-save markers, then the pending-resave markers. */
    val CLEAR_ALL_STATEMENTS: List<String> = listOf(DELETE_ALL_QUEUE, DELETE_ALL_PENDING_SAVE, DELETE_ALL_PENDING_RESAVE)

    /** Migration from schema version 4 to 5: adds the pending_save marker table. It is the same
     * CREATE TABLE IF NOT EXISTS text (now with the run_token column), so it cannot touch a queue
     * row and running it twice is harmless. MIGRATE_V4_TO_V5 is still CREATE_PENDING_SAVE: no
     * extra migration step. */
    const val MIGRATE_V4_TO_V5: String = CREATE_PENDING_SAVE

    /** Migration from schema version 5 to 6: adds the pending_resave marker table. It is the same
     * CREATE TABLE IF NOT EXISTS text, so it cannot touch a queue row and running it twice is
     * harmless. MIGRATE_V5_TO_V6 is still CREATE_PENDING_RESAVE: no extra migration step. */
    const val MIGRATE_V5_TO_V6: String = CREATE_PENDING_RESAVE
}
