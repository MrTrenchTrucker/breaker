package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AccountChangeGuard
import dev.breaker.dictation.auth.client.PreviousIdentity
import java.io.File

/**
 * The app's account-change guard. It runs at sign-in completion before the new keys are stored.
 * It compares the owner it last served with the identity the phone knows and the account being
 * signed in; when the evidence disagrees, or either cannot be read, it clears the previous
 * account's data before the new owner is recorded.
 *
 * [beforeStore] sets the sign-in marker first, then clears the queue, the cursor, the history and the voice
 * training data, and records the new owner last, so a crash before the marker is cleared leaves the marker set and
 * the start-up finish completes the rest. The marker stays set until [commit] or [abandon] ends the
 * sign-in. A failure inside [beforeStore] propagates and refuses the sign-in. No account id is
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
) : AccountChangeGuard {
    private var enteredThisAttempt = false
    private var lastPrevious: PreviousIdentity? = null

    override val beforeStoreEntered: Boolean get() = enteredThisAttempt

    override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
        enteredThisAttempt = true
        lastPrevious = previous
        val owner = ownerFile.read()
        if (shouldClear(owner, previous, newAccountId)) {
            markerFile.writeText("")
            clearQueue()
            clearCursor()
            clearRows()
            clearTombstones()
            clearTraining()
            ownerFile.write(newAccountId)
        } else {
            ownerFile.write(newAccountId)
        }
    }

    override fun commit() {
        markerFile.delete()
        enteredThisAttempt = false
        lastPrevious = null
    }

    /**
     * Ends a failed sign-in: puts the previous owner back and removes the marker. After a clear that already ran it
     * cannot bring the cleared data back, so the previous account's data stays gone while its owner is restored: it
     * fails closed, and nothing is cleared a second time.
     */
    override fun abandon() {
        if (enteredThisAttempt) {
            try {
                restoreOwner()
                markerFile.delete()
            } catch (e: Exception) {
                // A failed restore leaves the marker SET so the start-up finish heals it.
                // abandon never throws, so it can never mask the failure that caused it.
            }
        }
        enteredThisAttempt = false
        lastPrevious = null
    }

    /** A failed sign-in never leaves the new owner recorded while the live session is the old one. */
    private fun restoreOwner() {
        val previous = lastPrevious
        if (previous is PreviousIdentity.Known) {
            ownerFile.write(previous.accountId)
        } else {
            ownerFile.clear()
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
 * Builds the app's guard: the owner file beside the markers, the sign-in marker, and the four
 * clear steps the app owns. The queue and the cursor belong to the sync service and the rows and
 * the tombstones to the history store; the app hands all four in as lambdas.
 */
internal fun localAccountChangeGuard(
    filesDir: File,
    markers: ClearMarkers,
    clearQueue: () -> Unit,
    clearCursor: () -> Unit,
    clearRows: () -> Unit,
    clearTombstones: () -> Unit,
    clearTraining: () -> Unit,
): LocalAccountChangeGuard = LocalAccountChangeGuard(
    ownerFile = LocalOwnerFile(File(filesDir, LocalOwnerFile.FILE_NAME)),
    markerFile = markers.signInMarkerFile,
    clearQueue = clearQueue,
    clearCursor = clearCursor,
    clearRows = clearRows,
    clearTombstones = clearTombstones,
    clearTraining = clearTraining,
)
