package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Manages the on-disk layout of installed models.
 *
 * The store keeps one directory per model under [root]. Each directory holds
 * the model archive and a marker file recording the last verified digest.
 * A `.checksums` file written by an earlier version may still sit in a model
 * folder; it is never read, never written and never listed as a model file.
 *
 * Staging lives inside the models root so the move into a model directory is a
 * same-filesystem rename, not a copy: a crash never leaves a half-copied archive.
 *
 * A verified archive is unpacked into [EXTRACTED_DIR] inside the model
 * directory: written in a work directory in staging, then moved into place with
 * one rename, so a partly unpacked model is never visible. [delete] removes the
 * archive, the markers and the unpacked files together. [extractedDirectory] and
 * [extractionWorkDirectory] `require` a safe id; [isExtracted] and [removeExtracted] answer safely.
 *
 * Unsafe ids: [directoryFor] is the one place a bad id must be loud (it `require`s
 * a safe name), because it returns a path that callers will write to. The
 * question-answering calls - [isInstalled], [modelFiles], [lastVerifiedDigest],
 * [delete] - answer safely instead of throwing; the writing call - [markVerified] -
 * returns quietly without creating anything when the id is unsafe.
 *
 * @param remove deletes a model directory tree for [delete] and reports whether
 *   it is gone; it can be replaced so a test can make that delete fail.
 * @param discard deletes one file for [discardFailedDownload] and for the temporary
 *   file of a failed [writeStamp]; the default does not remove a non-empty
 *   directory, and it can be replaced so a test can make that delete fail.
 * @param lookup resolves a model id to its registry entry (the unpack profile); the real registry by default.
 * @param beforeMove runs between the temporary file's write and the atomic move of
 *   [writeStamp]; a test can make the move fail.
 */
class LocalModelStore(
    private val root: File,
    private val remove: (File) -> Boolean = { it.deleteRecursively() },
    private val discard: (File) -> Boolean = { it.delete() },
    private val beforeMove: (File) -> Unit = {},
    private val lookup: (String) -> ModelEntry? = ModelRegistry::byId,
) {

    companion object {
        /** Name of the marker file that records the last verified digest. */
        const val VERIFIED_FILE: String = ".verified"

        /** Name of a file an earlier version stored; it is only excluded from the model files now. */
        const val CHECKSUMS_FILE: String = ".checksums"

        /** Name of the staging directory (inside the models root). */
        const val STAGING_DIR: String = ".staging"

        /** Name of the model archive file inside each model directory. */
        const val ARCHIVE_NAME: String = "model.archive"

        /** Name of the directory inside each model directory that holds the unpacked model files. */
        const val EXTRACTED_DIR: String = "files"

        /** Suffix of the work directory (inside the staging directory) while a model is being unpacked. */
        const val EXTRACTING_SUFFIX: String = ".extracting"

        /**
         * Suffix of the previous archive's backup (inside the staging directory) during a
         * re-install. It is deliberately not the `.download` suffix, so the stale-staging sweep
         * cannot remove a backup that a rollback still needs.
         */
        const val BACKUP_SUFFIX: String = ".backup"

        /** Suffix of the temporary stamp file, in the same folder as the stamp. */
        const val TEMP_SUFFIX: String = ".tmp"

        /**
         * Returns true when [name] is safe to use as a model id.
         *
         * An id from an untrusted source must never become a path. This
         * check rejects path separators, dot-names (which would collide with
         * the staging directory and marker files), and any character outside
         * a conservative safe set.
         *
         * Rules: non-empty; length <= 64; not "." or ".."; no '/' or '\\';
         * does not start with '.'; every character is a letter, digit,
         * '.', '-', or '_'.
         */
        fun isSafeName(name: String): Boolean {
            if (name.isEmpty() || name.length > 64) return false
            if (name == "." || name == "..") return false
            if (name.startsWith('.')) return false
            if (name.contains('/') || name.contains('\\')) return false
            return name.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
        }
    }

    /**
     * Returns the directory for [modelId].
     *
     * @throws IllegalArgumentException if [modelId] is not a safe name.
     */
    fun directoryFor(modelId: String): File {
        require(isSafeName(modelId)) { "unsafe model id: '$modelId'" }
        return File(root, modelId)
    }

    /**
     * Returns true when [modelId] is installed: its directory exists and the
     * archive is a regular, non-empty file. A directory at the archive path
     * is not an installed model.
     *
     * An unsafe id answers false rather than throwing - a caller asking
     * "is this installed?" must not crash on a bad id.
     */
    fun isInstalled(modelId: String): Boolean {
        if (!isSafeName(modelId)) return false
        val dir = directoryFor(modelId)
        if (!dir.isDirectory) return false
        val archive = archiveFile(modelId)
        return archive.isFile && archive.length() > 0L
    }

    /**
     * Returns the archive file for [modelId]: `<root>/<id>/model.archive`.
     */
    fun archiveFile(modelId: String): File =
        File(directoryFor(modelId), ARCHIVE_NAME)

    /**
     * Returns a map of readable files in the model directory, keyed by
     * filename. The marker file ([VERIFIED_FILE]) and a leftover [CHECKSUMS_FILE] from an earlier version are excluded.
     *
     * An unsafe id answers with an empty map rather than throwing.
     */
    fun modelFiles(modelId: String): Map<String, File> {
        if (!isSafeName(modelId)) return emptyMap()
        val dir = directoryFor(modelId)
        if (!dir.isDirectory) return emptyMap()

        val excluded = setOf(VERIFIED_FILE, CHECKSUMS_FILE)
        return dir.listFiles()
            ?.filter { it.isFile && it.canRead() && it.name !in excluded }
            ?.associateBy { it.name }
            ?: emptyMap()
    }

    /**
     * Returns the sorted list of installed model ids.
     *
     * Only safe names are considered, and only models that pass
     * [isInstalled] are included.
     */
    fun installedModelIds(): List<String> {
        if (!root.isDirectory) return emptyList()

        return root.listFiles()
            ?.filter { it.isDirectory && isSafeName(it.name) }
            ?.map { it.name }
            ?.filter { isInstalled(it) }
            ?.sorted()
            ?: emptyList()
    }

    /**
     * Record that [modelId] was verified with [digest].
     *
     * Writes the digest to the `.verified` marker file inside the model
     * directory. Creates the directory if needed.
     *
     * An unsafe id returns quietly without creating anything - writing
     * a marker under a path derived from an untrusted id is never safe.
     */
    fun markVerified(modelId: String, digest: String) {
        if (!isSafeName(modelId)) return
        val dir = directoryFor(modelId)
        if (!dir.exists()) dir.mkdirs()
        File(dir, VERIFIED_FILE).writeText(digest)
    }

    /**
     * Returns the last verified digest for [modelId], or null if none
     * has been recorded or the marker file is unreadable.
     *
     * An unsafe id answers null rather than throwing.
     */
    fun lastVerifiedDigest(modelId: String): String? {
        if (!isSafeName(modelId)) return null
        val marker = File(directoryFor(modelId), VERIFIED_FILE)
        if (!marker.isFile || !marker.canRead()) return null
        return try {
            marker.readText().trim().ifEmpty { null }
        } catch (e: IOException) {
            null
        }
    }

    /**
     * Delete the model directory for [modelId] recursively, and the staging partials of
     * [modelId] with it: the download partial `<id>.download` and the unpack work directory
     * `<id>.extracting`. The backup `<id>.backup` survives a delete - see [backupFile]; it is
     * cleared by [removeStaleBackup] at the next install of the same id, not here.
     *
     * An unsafe id answers false rather than throwing - there is nothing
     * to delete for a name that can never have been a directory.
     *
     * @return true if the directory existed and was deleted, false if it
     *   did not exist or could not be removed. The staging cleanup is best-effort
     *   and does not change this answer.
     */
    fun delete(modelId: String): Boolean {
        if (!isSafeName(modelId)) return false
        clearStagingForDelete(modelId)
        val dir = directoryFor(modelId)
        if (!dir.exists()) return false
        return remove(dir)
    }

    /**
     * Removes the staging partials of [modelId] so a delete leaves nothing behind: the
     * download partial `<id>.download` (a file) and the unpack work directory
     * `<id>.extracting` (a directory). Best-effort - a partial that cannot be removed does
     * not change what [delete] reports about the model directory. The backup `<id>.backup`
     * is deliberately not touched here; see [backupFile].
     */
    private fun clearStagingForDelete(modelId: String) {
        val partial = File(stagingDirectory(), modelId + DOWNLOAD_SUFFIX)
        if (partial.isFile) discardFailedDownload(partial)
        val work = extractionWorkDirectory(modelId)
        if (work.isDirectory) {
            try {
                remove(work)
            } catch (e: Exception) {
                // Best-effort: the model directory result is what delete reports.
            }
        }
    }

    /**
     * Best-effort cleanup of a failed download.
     *
     * Catches its own failures and returns false, because a cleanup
     * failure must never mask the original reason the download was refused.
     *
     * @return true if the file was deleted, false otherwise.
     */
    fun discardFailedDownload(file: File): Boolean {
        return try {
            if (file.exists()) discard(file) else true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Returns the staging directory: `<root>/.staging`.
     *
     * Staging lives inside the models root so the move into a model
     * directory is a same-filesystem rename, not a copy - a crash can
     * therefore never leave a half-copied archive where the loader reads.
     */
    fun stagingDirectory(): File = File(root, STAGING_DIR)

    /**
     * Returns the directory that holds the unpacked files of [modelId]: `<root>/<id>/files`.
     *
     * @throws IllegalArgumentException if [modelId] is not a safe name.
     */
    fun extractedDirectory(modelId: String): File =
        File(directoryFor(modelId), EXTRACTED_DIR)

    /**
     * Returns true when the extracted directory of [modelId] holds all four files
     * of its unpack profile, each a regular file with at least one byte (extra
     * files do not matter). Anything less answers false, because a half-removed
     * earlier unpack can leave some files behind: a missing, empty or directory
     * name, an absent or plain-file directory, a model with no profile, an unsafe id.
     */
    fun isExtracted(modelId: String): Boolean =
        isSafeName(modelId) &&
            ExtractionProfiles.forModel(modelId, lookup)?.let { isExtracted(modelId, it) } == true

    /** The same for a [profile] the caller already resolved from its entry; the store's own lookup is not asked. */
    internal fun isExtracted(modelId: String, profile: ExtractionProfile): Boolean {
        if (!isSafeName(modelId)) return false
        val directory = extractedDirectory(modelId)
        if (!directory.isDirectory) return false
        return profile.files.all { name ->
            val file = File(directory, name)
            file.isFile && file.length() > 0L
        }
    }

    /**
     * Returns the work directory an unpack of [modelId] writes into:
     * `<root>/.staging/<id>.extracting`, on the same filesystem as the extracted
     * directory, so moving it into place is a rename.
     * @throws IllegalArgumentException if [modelId] is not a safe name.
     */
    fun extractionWorkDirectory(modelId: String): File {
        require(isSafeName(modelId)) { "unsafe model id: '$modelId'" }
        return File(stagingDirectory(), modelId + EXTRACTING_SUFFIX)
    }

    /**
     * Remove the unpacked files of [modelId], keeping the archive and the markers.
     * Nothing to remove (absent files, an unsafe id) answers true without asking
     * the remove function.
     *
     * @return true when no unpacked files are left, false when removing them failed.
     */
    fun removeExtracted(modelId: String): Boolean {
        if (!isSafeName(modelId)) return true
        val dir = extractedDirectory(modelId)
        if (!dir.exists()) return true
        return remove(dir)
    }

    /**
     * Returns the stamp recorded for the unpacked files of [modelId], or null when there is
     * none, it cannot be read or does not parse, or the id is unsafe.
     */
    internal fun readStamp(modelId: String): UnpackedStamp? {
        if (!isSafeName(modelId)) return null
        return UnpackedStamp.read(extractedDirectory(modelId))
    }

    /**
     * Writes [stamp] as the stamp file of the unpacked directory of [modelId]. An IOException
     * is thrown to the caller, as [markVerified] does. An unsafe id does nothing.
     */
    internal fun writeStamp(modelId: String, stamp: UnpackedStamp) {
        if (!isSafeName(modelId)) return
        val dir = extractedDirectory(modelId)
        val temp = File(dir, UnpackedStamp.FILE_NAME + TEMP_SUFFIX)
        try {
            temp.writeText(stamp.encode())
            beforeMove(temp)
            Files.move(temp.toPath(), File(dir, UnpackedStamp.FILE_NAME).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            discard(temp)
            throw e
        }
    }

    /**
     * Deletes one unpacked file of [modelId] through the same [discard] function as the other
     * deletes. Returns false for an unsafe id, for a [name] that is not one of the model's
     * profile file names, or when the delete fails; true when the file is gone.
     */
    internal fun deleteUnpackedFile(modelId: String, name: String): Boolean =
        isSafeName(modelId) &&
            ExtractionProfiles.forModel(modelId, lookup)?.let { deleteUnpackedFile(modelId, name, it) } == true

    /** The same for a [profile] the caller already resolved from its entry; the store's own lookup is not asked. */
    internal fun deleteUnpackedFile(modelId: String, name: String, profile: ExtractionProfile): Boolean {
        if (!isSafeName(modelId)) return false
        if (name !in profile.files) return false
        return discardFailedDownload(File(extractedDirectory(modelId), name))
    }

    /**
     * The backup of the previous archive during a re-install: `<root>/.staging/<id>.backup`.
     *
     * It lives in the staging directory, never in the model directory, so it is outside `files/`
     * (where exactly four names are pinned) and outside every name the store lists: [modelFiles]
     * and [installedModelIds] only read model directories, and [isInstalled] keys off the archive
     * inside one. It is NOT counted by `staleStagingBytes` and NOT removed by `sweepStaleStaging`
     * (both in InstallSupport.kt filter on the `.download` suffix), so a backup left by a crash
     * holds bytes the free-space check does not see and survives [delete]; [removeStaleBackup]
     * clears it at the next install of the same id.
     */
    internal fun backupFile(modelId: String): File =
        File(stagingDirectory(), modelId + BACKUP_SUFFIX)

    /**
     * Removes a backup left by an earlier crash so it cannot block the rename-aside of a new
     * re-install. Returns true when no backup remains. When it returns false the backup is still
     * in the way, so the caller's rename-aside fails and the install is refused with MOVE_FAILED.
     */
    internal fun removeStaleBackup(modelId: String): Boolean =
        discardFailedDownload(backupFile(modelId))

    /**
     * Puts the previous archive back after a rename-aside that did not lead to a usable install.
     * Returns true when the archive is back in place, or when there was nothing to restore. The
     * caller must leave the destination empty first: renameTo onto an existing target fails on
     * some file systems. Both paths are inside the models root, so this is a same-filesystem rename.
     */
    internal fun restoreBackup(modelId: String): Boolean {
        val backup = backupFile(modelId)
        return if (!backup.exists()) true else backup.renameTo(archiveFile(modelId))
    }
}
