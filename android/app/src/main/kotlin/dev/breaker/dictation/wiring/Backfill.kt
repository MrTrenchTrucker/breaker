package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.host.runBoundedOnOwnThread
import java.io.File

/**
 * Backfill pre-existing tombstones so each one has a delete queued.
 *
 * For every pending tombstone id whose id is not already in the sync queue, enqueue a delete
 * entry. Idempotent: a re-run is a no-op because [enqueueDelete] keeps the first entry
 * (INSERT OR IGNORE) and [isQueued] then reports the id as queued.
 *
 * The app calls this at start-up next to the retention purge, so tombstones that predate this
 * change still reach the server.
 */
fun backfillPendingTombstones(
    /** The ids of the tombstones waiting to travel, newest first. */
    pendingTombstoneIds: () -> List<String>,
    /** True when a row with [clientId] is already queued as a delete. A queued save does not count. */
    isDeleteQueued: (clientId: String) -> Boolean,
    /** Queues the deletion of [clientId] for the next push. Removes any queued save first. */
    enqueueDelete: (clientId: String) -> Unit,
) {
    for (id in pendingTombstoneIds()) {
        if (!isDeleteQueued(id)) enqueueDelete(id)
    }
}

/** Walk every page of pending USER tombstones and enqueue a delete for each one not queued yet.
 *
 * Page 1 is [pendingIds](limit); while a page returns exactly [limit] ids, the next page is
 * [pendingIdsAfter](last id of the page, [limit]); the walk stops when a page returns fewer than
 * [limit] ids. It is bounded by [maxPages] pages (a safety cap: 1000 pages at 1000 ids = 1,000,000
 * ids) so a damaged history store cannot make the start-up backfill walk for ever.
 *
 * The loop lives here so it can be tested without Android; [backfillPendingTombstones] is its
 * single-page form.
 */
internal fun backfillAllUserTombstonesChecked(
    /** Page 1: the newest [limit] pending tombstone ids, id descending. */
    pendingIds: (limit: Int) -> List<String>,
    /** The next page: ids below [lastId], id descending. */
    pendingIdsAfter: (lastId: String, limit: Int) -> List<String>,
    /** True when a row with [clientId] is already queued as a delete. A queued save does not count. */
    isDeleteQueued: (clientId: String) -> Boolean,
    /** Queues the deletion of [clientId] for the next push. Removes any queued save first. */
    enqueueDelete: (clientId: String) -> Unit,
    limit: Int = 1000,
    maxPages: Int = 1000,
): BackfillWalk {
    var lastId = ""
    var pages = 0
    var queued = 0
    var complete = false
    while (pages < maxPages) {
        val ids = if (lastId.isEmpty()) pendingIds(limit) else pendingIdsAfter(lastId, limit)
        if (ids.isEmpty()) {
            complete = true
            break
        }
        for (id in ids) {
            if (!isDeleteQueued(id)) {
                enqueueDelete(id)
                queued += 1
            }
        }
        lastId = ids.last()
        pages += 1
        // A short page is the last page: keyset pagination returns at most [limit] ids per page,
        // so fewer than [limit] means there is no page after this one. Stopping here avoids one
        // extra lookup that would come back empty.
        if (ids.size < limit) {
            complete = true
            break
        }
    }
    return BackfillWalk(queued = queued, complete = complete)
}

/**
 * What a paged backfill walk did: [queued] deletes were queued, and [complete] is true only when the walk
 * reached the end of the tombstones (an empty page or a short one). It is false when the page cap stopped the
 * walk first, even if that happened to be the last page, because the walk cannot tell.
 */
internal data class BackfillWalk(val queued: Int, val complete: Boolean)

/** The same walk, answering only how many deletes it queued. */
internal fun backfillAllUserTombstones(
    pendingIds: (limit: Int) -> List<String>,
    pendingIdsAfter: (lastId: String, limit: Int) -> List<String>,
    isDeleteQueued: (clientId: String) -> Boolean,
    enqueueDelete: (clientId: String) -> Unit,
    limit: Int = 1000,
    maxPages: Int = 1000,
): Int = backfillAllUserTombstonesChecked(pendingIds, pendingIdsAfter, isDeleteQueued, enqueueDelete, limit, maxPages).queued

/** Runs [push] on its own worker thread and returns once it finishes or [timeoutMillis] elapse.
 *
 * On timeout the push is abandoned: the push keeps running on its own worker and the caller moves
 * on, so a hanging push never blocks the caller — sign-out included. Every outcome is swallowed;
 * the caller learns only that the push finished or that the bound elapsed.
 */
fun boundedPush(push: () -> Unit, timeoutMillis: Long = 5_000) {
    // Each push runs on its OWN daemon thread, never the JVM common pool: a hung push must not
    // starve later sign-out pushes. The thread is created in host/AppThreads.kt, the one file that
    // may name a thread, and is abandoned once the bound elapses.
    runBoundedOnOwnThread("breaker-signout-push", timeoutMillis, push)
}

/** Finish an interrupted sign-out clear: when the clear marker is set, run the queue step, clear the
 * history tombstones and the pull cursor, take out the installed user model (the recordings stay), then remove the marker. Returns true when it did the
 * clear — the caller must then skip the backfill, so no delete is re-queued over a tombstone
 * being cleared. When the marker is not set it does nothing and returns false.
 *
 * A crash in the middle leaves the marker set: the next start finishes the clear.
 */
fun finishClearIfNeeded(
    clearMarkerIsSet: () -> Boolean,
    clearQueue: () -> Unit,
    clearTombstones: () -> Unit,
    clearPullCursor: () -> Unit,
    clearInstalledModel: () -> Unit,
    clearMarker: () -> Unit,
): Boolean {
    if (!clearMarkerIsSet()) return false
    clearQueue()
    clearTombstones()
    clearPullCursor()
    clearInstalledModel()
    clearMarker()
    return true
}

/**
 * The sign-out clear: set the sign-out marker, run the queue step ([SignOutQueue.clearWhenUnowned] in the app, which
 * keeps the queue of a named owner), clear the history tombstones and the pull cursor, take
 * out the installed user model (the recordings stay: only an account change clears them), then remove the marker.
 * Every step is named by the caller, so none can be left out. A step that throws leaves the marker set and the
 * next start finishes the clear ([finishClearIfNeeded] runs the same steps in the same order).
 */
fun signOutClear(
    markers: ClearMarkers,
    clearQueue: () -> Unit,
    clearTombstones: () -> Unit,
    clearPullCursor: () -> Unit,
    clearInstalledModel: () -> Unit,
) {
    markers.setSignOutClearMarker()
    clearQueue()
    clearTombstones()
    clearPullCursor()
    clearInstalledModel()
    markers.clearSignOutClearMarker()
}

/** Finish an interrupted sign-in clear: when the sign-in marker is set, clear the sync queue, the
 * pull cursor, the history rows and tombstones, the voice training data, write the owner from the stored session, then remove
 * the marker. Returns true when it did the clear — the caller must then skip the backfill. When the
 * marker is not set it does nothing and returns false.
 *
 * A crash in the middle leaves the marker set: the next start finishes the clear. The owner is
 * written from the stored session's account id; a session that is absent or of unknown identity
 * clears the owner file so it reads as absent. A record that cannot be read throws: the marker
 * stays set, the owner is not guessed, and the next start tries again (fail-closed).
 *
 * [endSession] ends the stored session and the account keys on this phone, after the owner is written: the
 * keys of the new person can stand beside the session of the first. When it throws, the marker stays set.
 */
fun finishSignInClearIfNeeded(
    signInMarkerIsSet: () -> Boolean,
    clearQueue: () -> Unit,
    clearCursor: () -> Unit,
    clearRows: () -> Unit,
    clearTombstones: () -> Unit,
    readStoredAccountId: () -> Long?,
    writeOwner: (Long) -> Unit,
    clearOwner: () -> Unit,
    clearMarker: () -> Unit,
    clearTraining: () -> Unit,
    endSession: () -> Unit,
): Boolean {
    if (!signInMarkerIsSet()) return false
    clearQueue()
    clearCursor()
    clearRows()
    clearTombstones()
    clearTraining()
    val stored = try {
        readStoredAccountId()
    } catch (readFailure: Exception) {
        return false
    }
    if (stored != null) {
        writeOwner(stored)
    } else {
        clearOwner()
    }
    endSession()
    clearMarker()
    return true
}

/** Runs the backfill only when sync is allowed; with sync off no queue file is touched at all. */
internal fun runBackfillWhenAllowed(syncOn: Boolean, backfill: () -> Unit): Boolean {
    if (!syncOn) return false
    backfill()
    return true
}

/**
 * The start-up finishes in one call: the interrupted sign-in clear first, then the interrupted
 * sign-out clear. The sign-in finish is fail-closed: a stored record that cannot be read leaves its
 * marker set, the owner is not guessed and the backfill is skipped, and the next start tries again.
 * The sign-in finish always clears the queue; the sign-out finish clears it only when no owner is on file, and
 * leaves the mark of that sign-out. The sign-in finish clears what the mark stands for, so it takes the mark away.
 * Returns true when the backfill must be skipped: a clear finished, or a marker is still set. The
 * owner file is the one beside the markers, built from [filesDir]. Only the sign-in finish runs [endSession];
 * the application class names it, held by a source gate, and the default leaves the session as it is.
 *
 * [endSessionWithoutKeys] runs last and ends a stored session that has no account keys beside it. It is left out while
 * the sign-in marker stands, because the sign-in finish ends the session then. It clears no store, so it does not
 * change the answer. When it throws, the start goes on and the next start tries again.
 */
fun finishStartUpClears(
    markers: ClearMarkers,
    filesDir: File,
    previousIdentity: () -> PreviousIdentity,
    clearQueue: () -> Unit,
    clearCursor: () -> Unit,
    clearRows: () -> Unit,
    clearTombstones: () -> Unit,
    clearTraining: () -> Unit,
    clearInstalledModel: () -> Unit,
    endSession: () -> Unit = {},
    endSessionWithoutKeys: () -> Unit = {},
): Boolean {
    val ownerFile = LocalOwnerFile(File(filesDir, LocalOwnerFile.FILE_NAME))
    val emptyQueue = { clearQueueAndName(filesDir, clearQueue) }
    val signInFinished = try {
        finishSignInClearIfNeeded(
            signInMarkerIsSet = { markers.signInClearMarkerIsSet() },
            clearQueue = emptyQueue,
            clearCursor = clearCursor,
            clearRows = clearRows,
            clearTombstones = clearTombstones,
            readStoredAccountId = {
                val identity = previousIdentity()
                if (identity is PreviousIdentity.Known) identity.accountId else null
            },
            writeOwner = { accountId -> ownerFile.write(accountId) },
            clearOwner = { ownerFile.clear() },
            clearMarker = {
                ownerFile.dropUnownedMark()
                markers.clearSignInClearMarker()
            },
            clearTraining = clearTraining,
            endSession = endSession,
        )
    } catch (failure: Exception) {
        false
    }
    val signOutFinished = finishClearIfNeeded(
        clearMarkerIsSet = { markers.signOutClearMarkerIsSet() },
        clearQueue = { clearQueueWhenUnowned(ownerFile, emptyQueue) },
        clearTombstones = clearTombstones,
        clearPullCursor = clearCursor,
        clearInstalledModel = clearInstalledModel,
        clearMarker = { markers.clearSignOutClearMarker() },
    )
    val signInUnfinished = markers.signInClearMarkerIsSet()
    if (!signInUnfinished) {
        try {
            endSessionWithoutKeys()
        } catch (failure: Exception) {
            // The session stays, and the next start tries again.
        }
    }
    return signOutFinished || signInFinished || signInUnfinished
}
