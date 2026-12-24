package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AccountChangeGuard
import dev.breaker.dictation.auth.client.PreviousIdentity
import java.io.File

/**
 * The app's account-change guard. It runs at sign-in completion before the new keys are stored.
 * It compares the owner it last served with the identity the phone knows and the account being
 * signed in; when the evidence disagrees, or either cannot be read, it clears the previous
 * account's data before the new owner is recorded. It clears whoever signs in while a clear is owed: the mark of a
 * sign-out without an owner lies beside the owner file, or the marker of a clear that did not end stands. Both stay
 * until a sign-in cleared to the end; [commit] takes the mark away, and a sign-in that fails leaves it.
 *
 * An account number names a person only together with its server, so [beforeStore] begins with [onSignIn], at every
 * sign-in: it tells the recording kept in memory which server this is.
 *
 * When it clears, [beforeStore] sets the sign-in marker first, then clears the recording kept for another try, the
 * queue, the cursor, the history and the voice training data, and records the new owner last, so a crash before the marker is cleared leaves the marker set and the start-up finish completes the rest. The marker stays set until [commit] or [abandon] ends the
 * sign-in. [clearAtSignOut] runs the same clear at a sign-out that cannot leave the mark.
 * A failure inside [beforeStore] propagates and refuses the sign-in. No account id is
 * logged and none is carried in a failure message.
 */
internal class LocalAccountChangeGuard(
    private val ownerFile: LocalOwnerFile,
    private val markerFile: File,
    private val clearQueue: () -> Unit,
    private val clearCursor: () -> Unit,
    private val clearRows: () -> Unit,
    private val clearTombstones: () -> Unit,
    private val clearTraining: () -> Unit,
    private val clearKept: () -> Unit = {},
    private val onSignIn: () -> Unit = {},
) : AccountChangeGuard {
    private var enteredThisAttempt = false
    private var lastPrevious: PreviousIdentity? = null

    /** The owner on file when the attempt began, and whether every clear step of the attempt ran to its end. */
    private var ownerBefore: OwnerState = OwnerState.None
    private var clearFinished = false

    /** Whether a clear is owed: read when an attempt begins, and false once a clear of it ran to its end. */
    private var clearOwed = false

    /** Everything of the person before, in one order for the account change and for [clearAtSignOut]. */
    private val personSteps: List<() -> Unit> = listOf(
        clearKept,  // first: a take that ends while the rest is cleared must not add a row
        clearQueue,
        clearCursor,
        clearRows,
        clearTombstones,
        clearTraining,
    )

    override val beforeStoreEntered: Boolean get() = enteredThisAttempt

    override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
        val owner = ownerFile.read()
        if (!enteredThisAttempt) {
            ownerBefore = owner
            clearFinished = false
            clearOwed = markerFile.exists() || ownerFile.unownedIsMarked()
        }
        enteredThisAttempt = true
        lastPrevious = previous
        onSignIn()  // every time: the same number can be another person of another server
        if (clearOwed || shouldClear(owner, previous, newAccountId)) {
            markerFile.writeText("")
            // The first failure stops it: the sign-in is refused, and an owner on file keeps what is left.
            for (step in personSteps) step()
            clearFinished = true
            clearOwed = false
            ownerFile.write(newAccountId)
        } else {
            ownerFile.write(newAccountId)
        }
    }

    /**
     * Clears at a sign-out what an account change clears, for a phone that cannot leave the mark. The sign-in marker
     * stands meanwhile: a clear that fails, or a process that ends in it, leaves the marker, and the start-up finish
     * or the next sign-in clears again. A marker that cannot be written does not stop the clear. Nobody keeps this
     * data, so a step that fails does not stop the others; the first failure is thrown after the last step.
     */
    fun clearAtSignOut() {
        try {
            markerFile.writeText("")
        } catch (unmarked: Exception) {
            // The steps below run without it.
        }
        var failure: Exception? = null
        for (step in personSteps) {
            try {
                step()
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        failure?.let { throw it }
        markerFile.delete()
    }

    override fun commit() {
        // The mark goes before the marker: a process that ends between the two clears once more.
        if (clearFinished) ownerFile.dropUnownedMark()
        markerFile.delete()
        enteredThisAttempt = false
        lastPrevious = null
    }

    /**
     * Ends a failed sign-in: puts the previous owner back and removes the marker. After a clear that already ran it
     * cannot bring the cleared data back, so the previous account's data stays gone while its owner is restored: it
     * fails closed, and nothing is cleared a second time. A clear that is owed and did not run to its end keeps the
     * marker.
     */
    override fun abandon() {
        if (enteredThisAttempt) {
            try {
                restoreOwner()
                if (!clearOwed) markerFile.delete()
            } catch (e: Exception) {
                // A failed restore leaves the marker SET so the start-up finish heals it.
                // abandon never throws, so it can never mask the failure that caused it.
            }
        }
        enteredThisAttempt = false
        lastPrevious = null
    }

    /**
     * A failed sign-in never leaves the new owner recorded while another account's session is live. With no live
     * session to name, the owner on file before the attempt goes back unless the clear ran to its end: after a sign-out the queue stays
     * on the phone, and without its owner the next person takes it over.
     */
    private fun restoreOwner() {
        val previous = lastPrevious
        val before = ownerBefore
        when {
            previous is PreviousIdentity.Known -> ownerFile.write(previous.accountId)
            clearFinished || before is OwnerState.None -> ownerFile.clear()
            before is OwnerState.Known -> ownerFile.write(before.accountId)
            // An unreadable owner always leads to a clear, and an unfinished clear leaves the file as it is.
            else -> Unit
        }
    }

    private fun shouldClear(owner: OwnerState, previous: PreviousIdentity, newAccountId: Long): Boolean {
        val ownerDiffers = owner is OwnerState.Known && owner.accountId != newAccountId
        val previousKnownDiffers = previous is PreviousIdentity.Known && previous.accountId != newAccountId
        val anyUnknown = owner is OwnerState.Unknown || previous is PreviousIdentity.Unknown
        return ownerDiffers || previousKnownDiffers || anyUnknown
    }
}

/**
 * Builds the app's guard: the owner file beside the markers, the sign-in marker, and the
 * clear steps the app owns. The queue and the cursor belong to the sync service and the rows and
 * the tombstones to the history store; the app hands them in as lambdas, and [clearKept] ends the takes of the account before and drops the recording kept in memory. [onSignIn] runs at every sign-in. The name on the queue goes
 * with the queue.
 */
internal fun localAccountChangeGuard(
    filesDir: File,
    markers: ClearMarkers,
    clearQueue: () -> Unit,
    clearCursor: () -> Unit,
    clearRows: () -> Unit,
    clearTombstones: () -> Unit,
    clearTraining: () -> Unit,
    clearKept: () -> Unit = {},
    onSignIn: () -> Unit = {},
): LocalAccountChangeGuard = LocalAccountChangeGuard(
    ownerFile = LocalOwnerFile(File(filesDir, LocalOwnerFile.FILE_NAME)),
    markerFile = markers.signInMarkerFile,
    clearQueue = { clearQueueAndName(filesDir, clearQueue) },
    clearCursor = clearCursor,
    clearRows = clearRows,
    clearTombstones = clearTombstones,
    clearTraining = clearTraining,
    clearKept = clearKept,
    onSignIn = onSignIn,
)
