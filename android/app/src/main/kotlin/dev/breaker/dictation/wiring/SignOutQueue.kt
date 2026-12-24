package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import java.io.File

/**
 * The queue step of a sign-out. Waiting takes, parked rows and queued deletes stay on the phone while an owner is on
 * file: the same person sends them after the next sign-in, and [LocalAccountChangeGuard] clears them when another
 * person signs in. With no owner on file nobody can tell the next person apart, so the queue is cleared, and the data
 * that stays gets a mark, so that the next sign-in clears it whoever signs in.
 *
 * The owner file holds an account id alone, so [nameQueue] puts the name of the person on the queue as well.
 *
 * [recordOwner] runs before the logout, while the stored session can be read. The mark is written there too: a process
 * that ends between the two leaves a phone that does not know whose data it holds, never one that looks clean.
 * [clearWhenUnowned] is the queue step of [signOutClear]; the start-up finish of an interrupted sign-out follows the
 * same rule.
 */
internal class SignOutQueue(
    private val ownerFile: LocalOwnerFile,
    private val identity: () -> PreviousIdentity,
    private val nameQueue: () -> Unit,
    private val clearPerson: () -> Unit,
    private val clearQueue: () -> Unit,
) {
    /**
     * Whether [clearWhenUnowned] tries the mark once more: each sign-out sets it in [recordOwner] before it reads it.
     * Sign-outs can overlap. Another one sets it to false only at its own start, after its own clear worked, or after
     * its own second try of the mark: each time it has just done, or does next, what the field asked for. One order
     * escapes this, when the field is set between the read and the reset of the other: one second try is left out.
     */
    private var markOwed = false

    /**
     * Files the waiting rows under the account of the stored session: when no owner is on file, when the owner on
     * file is another account, and when the owner file cannot be read. A stored record that names no account changes
     * nothing, so an owner file that cannot be read stays then and the guard clears on it.
     *
     * A mark that stands goes once the owner is on file: the data is that of the person the record names, because a
     * sign-in stores its record only after the guard cleared what a mark stands for.
     */
    fun fileOwner() {
        val stored = identity() as? PreviousIdentity.Known ?: return
        if (ownerFile.read() != OwnerState.Known(stored.accountId)) ownerFile.write(stored.accountId)
        ownerFile.dropUnownedMark()
        nameQueue()
    }

    /**
     * The step of a sign-out before its logout: [fileOwner], and when no owner is on file after it, also because it
     * failed, the mark. When the mark cannot be written nothing would tell the next sign-in to clear, so
     * [clearPerson] takes everything of this person away at once, while the stored session is there. When that fails
     * too, [clearWhenUnowned] tries the mark once more: the logout in between deletes files and can make room.
     */
    fun recordOwner() {
        markOwed = false
        try {
            fileOwner()
        } finally {
            if (ownerFile.read() is OwnerState.None) markOrClear()
        }
    }

    private fun markOrClear() {
        try {
            ownerFile.markUnowned()
        } catch (unmarked: Exception) {
            markOwed = true
            clearPerson()
            markOwed = false
        }
    }

    /** Whether an owner is on file. False on a phone nobody signed in on; a file that cannot be read counts as one. */
    fun ownerOnFile(): Boolean = ownerFile.read() !is OwnerState.None

    /** Clears the queue only when no owner is on file. A mark that is owed is written first. */
    fun clearWhenUnowned() {
        try {
            if (markOwed && ownerFile.read() is OwnerState.None) ownerFile.markUnowned()
        } finally {
            markOwed = false
            clearQueueWhenUnowned(ownerFile, clearQueue)
        }
    }
}

/** The keep rule in one place: [clearQueue] runs only when [ownerFile] is absent. */
internal fun clearQueueWhenUnowned(ownerFile: LocalOwnerFile, clearQueue: () -> Unit) {
    if (ownerFile.read() is OwnerState.None) clearQueue()
}

/**
 * Builds the queue step over the owner file in [filesDir], the file the account-change guard reads. [clearPerson] clears
 * what the guard clears at an account change.
 */
internal fun signOutQueue(
    filesDir: File,
    identity: () -> PreviousIdentity,
    nameQueue: () -> Unit = {},
    clearPerson: () -> Unit = { error("no clear of the person's data is given") },
    clearQueue: () -> Unit,
): SignOutQueue {
    val ownerFile = LocalOwnerFile(File(filesDir, LocalOwnerFile.FILE_NAME))
    return SignOutQueue(ownerFile, identity, nameQueue, clearPerson) { clearQueueAndName(filesDir, clearQueue) }
}
