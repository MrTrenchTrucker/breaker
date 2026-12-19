package dev.breaker.dictation.history

import android.content.Context
import android.util.Log
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.Clock
import dev.breaker.dictation.core.port.HistoryChangeListener
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.core.port.PullSink
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Transcription history on the phone's own database.
 *
 * Three things this class is careful about, and each is a way a history store
 * loses a user's dictation:
 *
 * 1. **Nothing is skipped on the way in.** [save] has no branch on the source
 *    (F7). A server transcription is stored exactly like a local one, so
 *    switching engines never makes a dictation disappear, and an id that comes
 *    back — a retry, a re-sync — replaces its own row rather than arriving
 *    twice.
 *
 * 2. **The retention boundary is exact.** [purgeExpired] keeps every row created
 *    at or after the cutoff and removes every row created before it.
 *    `RetentionPolicy` supplies the cutoff instant only; the strict less-than is
 *    `RetentionBoundary`'s predicate, run in SQL, and `RetentionPolicy.isExpired`
 *    is modelled and tested, not shipped. The delete and the tombstone sweep are
 *    separate calls, so the cleanup can never take a tombstone that a delete
 *    still depends on.
 *
 * 3. **A delete leaves a tombstone, and a re-save can undo it.** [delete]
 *    removes the row and records why, in one transaction. A row that vanishes
 *    without a tombstone is a row the server still has, and the next sync hands
 *    it back. A [save] of an id that holds a tombstone whose reason is
 *    `Tombstone.Reason.USER` removes that tombstone in the same transaction as
 *    the row: the user's new dictation is the undo of the user's own delete.
 *
 * Tombstones are written and kept. A save removes the tombstone its own id holds
 * when its reason is the local delete; a REMOTE or RETENTION tombstone is held
 * across a re-save. Only USER tombstones travel: [pendingTombstoneIds] and
 * [pendingTombstoneIdsAfter], which the app's start-up backfill reads, list USER
 * ones only, so a held tombstone never queues a delete of a live row (#62; the
 * rule by reason is in ADR-035's amendment of 2026-12-06). The app sweeps them
 * by age through [sweepExpiredTombstones].
 *
 * The store is the rules; `HistoryDatabase` is the storage; time arrives
 * through [Clock] so the boundary is reproducible in a test instead of being
 * whatever the wall clock happened to say.
 *
 * Built only through [create]. The constructor is internal because it takes the
 * storage seam, which is not part of this module's surface. It takes no
 * retention window: the window is the fixed ADR-010 precise rule, not something
 * a caller chooses.
 */
class SqliteHistoryStore internal constructor(
    private val database: HistoryDatabase,
    private val clock: Clock,
    private val report: (String) -> Unit = { message -> Log.w(TAG, message) },
) : HistoryStore, PullSink {

    private val retention = RetentionPolicy()

    /**
     * Store [transcription], replacing any row already held under its id.
     *
     * Blank text is stored. Recording silence transcribes to nothing, and
     * whether that is worth keeping is not this module's call — dropping it
     * here would mean the user cannot see that a dictation happened at all.
     *
     * Saving an id that holds a tombstone whose reason is
     * `Tombstone.Reason.USER` removes that tombstone in the same transaction
     * as the row: the user's new dictation is the undo of the user's own
     * delete, and the undo and the row must stand or fall together. A tombstone
     * whose reason is another kind of delete is left in place.
     */
    override fun save(transcription: Transcription) {
        saveReportingResave(transcription)
    }

    /**
     * Saves like [save] and reports whether this save cleared the user's own
     * delete mark of the id: true when a USER tombstone was removed in the same
     * transaction, false on a first save or when the tombstone is another reason.
     */
    override fun saveReportingResave(transcription: Transcription): Boolean {
        val row = TranscriptionRow.of(transcription)
        val cleared = database.transaction {
            database.save(row)
            // The clear is part of this same transaction: a failure in either
            // the row or the clear takes both back.
            database.deleteTombstoneByIdAndReason(row.id, Tombstone.Reason.USER)
        }
        return cleared > 0
    }

    /**
     * The [limit] most recent transcriptions, newest first.
     *
     * Ties on creation time are broken by id, descending, so the same rows come
     * back in the same order: two rows saved in the same millisecond do not swap
     * places between calls.
     */
    override fun list(limit: Int): List<Transcription> {
        require(limit >= 0) { "limit cannot be negative: $limit" }
        if (limit == 0) return emptyList()
        return database.newest(limit).mapNotNull { row ->
            if (row.toSourceOrNull() == null) {
                report("history row ${row.id} has an unknown source '${row.source}'; it stays stored")
                null
            } else {
                row.toTranscription()
            }
        }
    }

    /**
     * Delete one transcription and record a tombstone for it.
     *
     * Returns true when a row was removed. An unknown id removes nothing and
     * leaves no tombstone: there was no local row to delete, and inventing a
     * tombstone for text this device never held would tell the server to delete
     * something the user never asked it to.
     */
    override fun delete(id: String): Boolean {
        val removed = database.transaction {
            val didDelete = database.deleteById(id)
            if (didDelete) {
                database.putTombstone(
                    Tombstone(
                        id = id,
                        deletedAt = clock.nowEpochMillis(),
                        reason = Tombstone.Reason.USER,
                    ),
                )
            }
            didDelete
        }
        return removed
    }

    /**
     * Remove every transcription that has fallen out of the retention window
     * (F28).
     *
     * The cutoff comes from `RetentionPolicy` and is the *only* thing that
     * decides what goes. A row created exactly at the cutoff is kept; one
     * millisecond earlier is removed.
     *
     * Every removed row is tombstoned, in the same transaction as the delete, so
     * that a sync carrying the tombstone lets the server drop its copy too and
     * history does not come back on the next sync. Tombstones for these rows are
     * *not* swept here — a tombstone that has not been pushed yet is the only
     * record that the delete exists, and this module has no way to know whether
     * sync has carried it. Sweeping tombstones is a separate, explicit call, and
     * nothing makes it yet.
     */
    fun purgeExpired(): PurgeReport = purgeExpired(clock.nowEpochMillis())

    /** [purgeExpired] against an explicit [now] in epoch milliseconds. */
    internal fun purgeExpired(now: Long): PurgeReport {
        val cutoff = retention.cutoff(java.time.Instant.ofEpochMilli(now)).toEpochMilli()
        return database.transaction {
            val doomed = database.idsCreatedBefore(cutoff)
            val removed = database.deleteCreatedBefore(cutoff)
            doomed.forEach { id ->
                database.putTombstone(Tombstone(id, deletedAt = now, reason = Tombstone.Reason.RETENTION))
            }
            PurgeReport(purged = removed, tombstoned = doomed.size, cutoff = cutoff)
        }
    }

    /**
     * Drop tombstones recorded before the tombstone window, once sync has had
     * the window to carry them.
     *
     * Separate from [purgeExpired] on purpose. Folding the two together would
     * mean a cleanup that expires transcriptions also expires the record of
     * the deletes that did not reach the server yet, and the deletes would then
     * never happen at all.
     */
    internal fun purgeExpiredTombstones(): TombstonePurgeReport = purgeExpiredTombstones(clock.nowEpochMillis())

    /**
     * Drops the tombstones recorded before the tombstone window and answers how many it dropped. Public for the
     * app's start-up path, which calls it only after a complete tombstone backfill and under the same clock guard
     * as the row purge ([purgeExpired]); that is its only shipped caller.
     */
    fun sweepExpiredTombstones(): Int = purgeExpiredTombstones().dropped

    /** [purgeExpiredTombstones] against an explicit [now] in epoch milliseconds. */
    internal fun purgeExpiredTombstones(now: Long): TombstonePurgeReport {
        val cutoff = retention.tombstoneCutoff(java.time.Instant.ofEpochMilli(now)).toEpochMilli()
        val dropped = database.transaction { database.deleteTombstonesRecordedBefore(cutoff) }
        return TombstonePurgeReport(dropped = dropped, cutoff = cutoff)
    }

    /**
     * The tombstones waiting to travel, newest first.
     *
     * A stored row whose reason this module does not know is skipped, reported and
     * left on file. One unreadable row must not stop the tombstones behind it,
     * and a tombstone dropped on read is a delete the server never learns about
     * — the deleted row comes back on the next sync. Nothing is deleted here: a
     * tombstone goes only when the age sweep takes it.
     */
    internal fun pendingTombstones(limit: Int): List<Tombstone> {
        require(limit >= 0) { "limit cannot be negative: $limit" }
        if (limit == 0) return emptyList()
        return database.newestTombstones(limit).mapNotNull { row ->
            if (row.toTombstoneOrNull() == null) {
                report("history tombstone ${row.id} has an unknown reason '${row.reason}'; it stays stored")
                null
            } else {
                row.toTombstone()
            }
        }
    }

    /** The ids of the USER tombstones waiting to travel, id descending, for the app's start-up backfill: page 1. */
    fun pendingTombstoneIds(limit: Int): List<String> {
        require(limit >= 0) { "limit cannot be negative: $limit" }
        if (limit == 0) return emptyList()
        return userTombstoneIds(database.newestUserTombstones(limit))
    }

    /** The next page of USER tombstones: ids below [lastId], id descending, for the backfill's keyset walk. */
    fun pendingTombstoneIdsAfter(lastId: String, limit: Int): List<String> {
        require(limit >= 0) { "limit cannot be negative: $limit" }
        if (limit == 0) return emptyList()
        return userTombstoneIds(database.newestUserTombstonesAfter(lastId, limit))
    }

    private fun userTombstoneIds(rows: List<Tombstone.StoredRow>): List<String> =
        rows.mapNotNull { row ->
            if (row.toTombstoneOrNull() == null) {
                report("history tombstone ${row.id} has an unknown reason '${row.reason}'; it stays stored")
                null
            } else {
                row.toTombstone().id
            }
        }

    /** Delete every tombstone: sign-out clears the queue and the tombstones together. */
    fun clearAllTombstones() = database.transaction { database.deleteAllTombstones() }

    /**
     * Remove every stored row, of every source, for the account-change clear. It writes no
     * tombstone: these rows are the previous account's, not deletes the server should hear about.
     * Returns how many rows went. It is not a PullSink call and no pull path calls it; the app's
     * account-change guard is its only caller.
     *
     * Two steps, both on statements this module already pins: the rows created before the far end
     * of time go in one delete, then any row left (one stamped at that very end, which is not
     * "before" it) goes by id, read raw so a row of a source this build does not know goes too.
     */
    fun clearAll(): Int = database.transaction {
        var removed = database.deleteCreatedBefore(Long.MAX_VALUE)
        for (row in database.newest(Int.MAX_VALUE)) {
            if (database.deleteById(row.id)) removed++
        }
        removed
    }

    /**
     * Apply a delete that was made elsewhere — on the web front end, or on
     * another device — and keep a tombstone so the delete still reaches
     * everyone else (F34).
     *
     * Returns true when this device held a row to remove. A delete for text
     * this device never had is still recorded: the user deleted it somewhere,
     * and the tombstone stops a pulled row of that id from bringing it back
     * here. It never travels: the server already holds the delete, so the
     * start-up backfill reads USER tombstones only. It is held across a local
     * re-save of the id.
     *
     * The sync module's PullApplier calls this for every pulled delete.
     */
    override fun applyRemoteDelete(id: String, deletedAt: Long): Boolean {
        val removed = database.transaction {
            val removedRow = database.deleteById(id)
            database.putTombstone(
                Tombstone(id = id, deletedAt = deletedAt, reason = Tombstone.Reason.REMOTE),
            )
            removedRow
        }
        if (removed) tellListeners()
        return removed
    }

    /**
     * Apply a pulled live row.
     *
     * (a) a local tombstone of any reason: the row is NOT stored and the tombstone stays; the case
     * of reviving a row from another device is left open, nothing is lost because the server keeps
     * the row.
     * (a2) a row whose `createdAt` is strictly before the retention cutoff (the same cutoff
     * `purgeExpired` applies, from `clock.nowEpochMillis()`): the row is NOT stored, no tombstone
     * is written for it, and the answer is false. A row created exactly at the cutoff is stored.
     * (c) otherwise: store it, one row per id, replacing a held row.
     *
     * Returns true when the row was stored, false when the store refused it because this device
     * holds a tombstone for that id or because the row is older than the window; nothing is stored
     * then and any tombstone stays.
     *
     * The check and the write are one transaction. This store reads a tombstone only for that
     * refusal. Nothing outside the tests calls this yet; rule (b) (an id waiting unsent in the
     * sync push queue) is sync's, not history's.
     */
    override fun applyRemoteRow(row: Transcription): Boolean {
        val stored = database.transaction {
            if (database.hasTombstone(row.id)) false
            else if (row.createdAt < retention.cutoff(java.time.Instant.ofEpochMilli(clock.nowEpochMillis())).toEpochMilli()) false
            else {
                database.save(TranscriptionRow.of(row))
                true
            }
        }
        if (stored) tellListeners()
        return stored
    }

    /** The listeners told of each change the pull stores or removes, in the order they were added. */
    private val listeners = CopyOnWriteArrayList<HistoryChangeListener>()

    override fun addChangeListener(listener: HistoryChangeListener) {
        listeners.addIfAbsent(listener)
    }

    override fun removeChangeListener(listener: HistoryChangeListener) {
        listeners.remove(listener)
    }

    /**
     * Tells every listener of a change the pull made. A listener that throws is reported and the
     * the other listeners are told, so a failing listener never stops the pull that is applying rows.
     */
    private fun tellListeners() {
        for (listener in listeners) {
            try {
                listener.onHistoryChanged()
            } catch (failure: RuntimeException) {
                report("history change listener failed: ${failure.javaClass.simpleName}")
            }
        }
    }

    /** How many transcriptions are on file, tombstones excluded. */
    internal fun count(): Int = database.countTranscriptions()

    /** Reads the row with [clientId], or null when no row is stored for that id. Logs nothing. */
    fun rowById(clientId: String): Transcription? =
        database.rowById(clientId)?.toTranscriptionOrNull()

    /** Release the database handle. */
    internal fun close() = database.close()

    companion object {
        private const val TAG = "BreakerHistory"

        /**
         * The store on the phone's own SQLite, in the app-private database.
         *
         * The one way to build a [SqliteHistoryStore]. [clock] is the time source
         * every timestamp and every retention decision is taken from.
         *
         * Create it once per process and share it. Each call opens its own handle
         * on the same database file, so two stores on one file would contend for
         * the write lock (expected from how SQLite locks a file; no test here
         * shows it).
         */
        fun create(context: Context, clock: Clock): SqliteHistoryStore =
            SqliteHistoryStore(SqliteHistoryDatabase(context), clock)
    }
}
