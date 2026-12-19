package dev.breaker.dictation.sync

/** The two reads of the queue storage that the pull applier needs. */
internal interface QueueProbe {

    /** True when a row with [clientId] is in the queue table. Parked rows count. */
    fun isQueued(clientId: String): Boolean

    /** The client ids of every queue row, parked or not, oldest first (by seq). */
    fun queuedIds(): List<String>

    /**
     * Drop EVERY queue row of [clientId] — its SAVE, any delete row, and any parked mark —
     * and its resave mark, WITHOUT inserting a delete row.
     *
     * The pull applier calls this after it applies a server delete: the server already
     * holds the delete, so pushing a delete row again would duplicate it, and leaving the
     * unsent save queued would let the next drain push it and resurrect the item. The
     * local-delete path ([QueuedSyncService.enqueueDelete]) removes the save, inserts the
     * delete row and clears the mark; this is the same removal minus the delete row.
     *
     * It removes all rows of that id, not only a save: the queue statement behind it has no
     * kind filter, so a stray delete row or a parked row of the same id goes too.
     *
     * Abstract, not a default no-op: every implementation must remove, so no caller can
     * silently get a no-op. The production implementation is [SqliteSyncQueueDatabase].
     */
    fun dropQueuedSave(clientId: String)
}
