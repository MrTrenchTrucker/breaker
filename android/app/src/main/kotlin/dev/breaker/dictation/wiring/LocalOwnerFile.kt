package dev.breaker.dictation.wiring

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Who owns the local data: the account whose rows and sync queue live in this app's files.
 *
 * [None] means no owner file exists. [Known] means the file holds a valid account id. [Unknown] means
 * the file exists but cannot be read as an account id; an Unknown owner counts as a differing owner,
 * the same rule the previous identity uses.
 */
internal sealed interface OwnerState {
    /** No owner file: nothing has claimed this data. */
    object None : OwnerState

    /** The owner file holds the account id [accountId]. */
    data class Known(val accountId: Long) : OwnerState

    /** The owner file exists but is not a readable account id. */
    object Unknown : OwnerState
}

/**
 * The owner marker: one plain file in the app's files directory, beside the sign-out marker, holding
 * the account id and nothing else. Writes go to a temporary file beside the target and are renamed
 * over it in one atomic step, so a reader never sees a half-written owner and a failed write leaves
 * the old owner and no temporary file behind. The owner is never logged and never put in a message.
 *
 * Beside it can lie the mark of a sign-out that found no owner: an empty file, which names nobody. The history of that
 * person stays on the phone and nobody can tell whose it is, so the next sign-in clears it. The owner reads as absent
 * meanwhile.
 */
internal class LocalOwnerFile(private val file: File) {
    private val unownedMark: File = File(file.absoluteFile.parentFile, UNOWNED_FILE_NAME)

    /** The current owner: [OwnerState.None] when the file is absent, [OwnerState.Unknown] when it
     * cannot be read as an account id. */
    fun read(): OwnerState {
        if (!file.isFile) return OwnerState.None
        if (file.length() > SIZE_LIMIT) return OwnerState.Unknown
        val text = try {
            file.readText().trim()
        } catch (e: Exception) {
            return OwnerState.Unknown
        }
        val id = text.toLongOrNull() ?: return OwnerState.Unknown
        if (id < 1) return OwnerState.Unknown
        return OwnerState.Known(id)
    }

    /** Claims this data for account [accountId], atomically. */
    fun write(accountId: Long) {
        val folder: File = file.absoluteFile.parentFile ?: throw IOException("no folder")
        Files.createDirectories(folder.toPath())
        val temp: File = File(folder, file.name + TEMP_SUFFIX)
        try {
            Files.write(temp.toPath(), accountId.toString().toByteArray(StandardCharsets.UTF_8))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            discard(temp)
            throw e
        }
    }

    /** Removes the owner so the data reads as unowned. */
    fun clear() {
        if (!file.delete() && file.exists()) {
            throw IOException("could not delete " + file.name)
        }
    }

    /** Marks the data of this phone as the data of a person nobody can name. Throws when the mark cannot be written. */
    fun markUnowned() = unownedMark.writeText("")

    /** Whether the data of this phone is marked as nobody's. */
    fun unownedIsMarked(): Boolean = unownedMark.isFile

    /** Takes the mark away. A mark that stays makes the next sign-in clear once more. */
    fun dropUnownedMark() {
        unownedMark.delete()
    }

    /** Drops a leftover temporary file; safe to call when it was never created. */
    private fun discard(temp: File) {
        try {
            Files.deleteIfExists(temp.toPath())
        } catch (e: IOException) {
            // A leftover temporary file is overwritten by the next write.
        }
    }

    companion object {
        /** The owner file name, in the same directory the sign-out marker uses. */
        const val FILE_NAME: String = "local-owner"
        private const val UNOWNED_FILE_NAME: String = "unowned-data"
        private const val TEMP_SUFFIX: String = ".tmp"

        /** An account id is at most 20 characters; anything larger is garbled, not an owner. */
        private const val SIZE_LIMIT: Long = 64L
    }
}