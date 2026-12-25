package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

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
 * one rename, so a partly unpacked model is never visible. An install builds the whole model in staging and swaps
 * it in ([ModelSwap]). [delete] removes the archive, the markers and the unpacked files together. [extractedDirectory]
 * and [extractionWorkDirectory] `require` a safe id; [isExtracted] and [removeExtracted] answer safely.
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
 * @param rename moves a model folder or an archive of [ModelSwap]; a test can make it fail.
 * @param sync puts the bytes of one written file on the disk, so that a power cut after the swap finds them.
 * @param attributesOf looks at one path for every decision that can cost a model ([FileLook]); a test can make it fail.
 */
class LocalModelStore(
    private val root: File,
    private val remove: (File) -> Boolean = { it.deleteRecursively() },
    private val discard: (File) -> Boolean = { it.delete() },
    private val beforeMove: (File) -> Unit = {},
    rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    private val sync: (File) -> Unit = { file -> RandomAccessFile(file, "rw").use { it.fd.sync() } },
    attributesOf: (File) -> BasicFileAttributes = ::attributesOnDisk,
    private val lookup: (String) -> ModelEntry? = ModelRegistry::byId,
) {

    /** How this store looks at a file before it judges it. */
    internal val looks = FileLook(attributesOf)

    /** The copies of a model in staging, the swap, and the one lock around them. */
    internal val swap = ModelSwap(root, File(root, STAGING_DIR), remove, ::discardFailedDownload, rename, looks)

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

        /** Suffix of the archive an earlier version of the app moved aside (in staging) during a re-install. */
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
     * is not an installed model. When there is no archive, a whole copy that waits in staging
     * is brought home first ([recoverSwap]), because most callers ask here and never load.
     *
     * An unsafe id answers false rather than throwing - a caller asking
     * "is this installed?" must not crash on a bad id.
     */
    fun isInstalled(modelId: String): Boolean = recoverSwap(modelId) == true

    /**
     * Finishes a swap a stopped process left half done and answers whether [modelId] is installed; null when that is
     * not known now, see [ModelSwap.heal]. An unsafe id answers false.
     */
    internal fun recoverSwap(modelId: String): Boolean? = if (isSafeName(modelId)) swap.heal(modelId) else false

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
     * Writes the same marker into [copy], a model folder under construction, and puts its archive and the marker on
     * the disk. An IOException is thrown to the caller.
     */
    internal fun markStaged(copy: File, digest: String) {
        sync(File(copy, ARCHIVE_NAME))
        val marker = File(copy, VERIFIED_FILE)
        marker.writeText(digest)
        sync(marker)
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
     * The user's delete of [modelId]: the model folder, and in staging the download partial `<id>.download`, the
     * work directory `<id>.extracting` and the copies a swap left there. The backup `<id>.backup` stays; the next
     * install of the same id clears it. An unsafe id answers false.
     *
     * @return true if the directory existed and was deleted, false if it did not exist or could not be removed,
     *   or when a copy in staging stays that would come back.
     */
    fun delete(modelId: String): Boolean {
        if (!isSafeName(modelId)) return false
        clearStagingForDelete(modelId)
        return swap.deleteAll(modelId)
    }

    /**
     * A load's delete of a copy it judged bad: only the model folder, and only while the count of swaps is still
     * [seen]. Staging is left alone: a download may be running there, or the last good copy may wait there.
     */
    internal fun delete(modelId: String, seen: Int): Boolean = isSafeName(modelId) && swap.deleteJudged(modelId, seen)

    /** Removes the partials of [modelId] for [delete]; one that cannot be removed does not change its answer. */
    private fun clearStagingForDelete(modelId: String) {
        discardFailedDownload(File(stagingDirectory(), modelId + DOWNLOAD_SUFFIX))
        val work = extractionWorkDirectory(modelId)
        if (work.isDirectory) {
            try {
                remove(work)
            } catch (e: Exception) {
                // Best effort: the model directory is what delete reports.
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

    /** The directory that holds the unpacked files of [modelId], `<root>/<id>/files`; an unsafe id throws. */
    fun extractedDirectory(modelId: String): File =
        File(directoryFor(modelId), EXTRACTED_DIR)

    /**
     * Returns true when the extracted directory of [modelId] holds all four files
     * of its unpack profile, each a regular file with at least one byte (extra
     * files do not matter). Anything less answers false, because a half-removed
     * earlier unpack can leave some files behind: a missing, empty or directory
     * name, an absent or plain-file directory, a model with no profile, an unsafe id.
     *
     * A model that can never load again ([isUnprovable]) answers false too: the app then offers its download, and the
     * copy stays on the disk until the new one takes its place.
     */
    fun isExtracted(modelId: String): Boolean {
        if (!hasUnpackedFiles(modelId)) return false
        val entry = lookup(modelId) ?: ModelRegistry.byKeywordId(modelId) ?: return true
        return !isUnprovable(modelId, entry.sizeBytes)
    }

    /** The question about the four files alone. */
    internal fun hasUnpackedFiles(modelId: String): Boolean =
        isSafeName(modelId) &&
            ExtractionProfiles.forModel(modelId, lookup)?.let { isExtracted(modelId, it) } == true

    /**
     * True when nothing can prove the installed archive of [modelId] any more: its records are spent
     * ([ModelRecords.areSpent]) and it was seen to have another size than the registry pins.
     */
    internal fun isUnprovable(modelId: String, pinnedBytes: Long): Boolean {
        if (!records(modelId).areSpent) return false
        val archive = looks.at(archiveFile(modelId))
        return archive is Look.There && archive.size != pinnedBytes
    }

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

    /** The work directory an unpack of [modelId] writes into, `<root>/.staging/<id>.extracting`; an unsafe id throws. */
    fun extractionWorkDirectory(modelId: String): File {
        require(isSafeName(modelId)) { "unsafe model id: '$modelId'" }
        return File(stagingDirectory(), modelId + EXTRACTING_SUFFIX)
    }

    /** Removes the unpacked files of [modelId], keeping the archive and the markers; true when none are left. */
    fun removeExtracted(modelId: String): Boolean {
        if (!isSafeName(modelId)) return true
        val dir = extractedDirectory(modelId)
        if (!dir.exists()) return true
        return remove(dir)
    }

    /** The stamp of [modelId], or null when there is none, it cannot be read or does not parse, or the id is unsafe. */
    internal fun readStamp(modelId: String): UnpackedStamp? {
        if (!isSafeName(modelId)) return null
        return UnpackedStamp.read(extractedDirectory(modelId))
    }

    /** The two records of the installed copy of [modelId], read now. */
    internal fun records(modelId: String): ModelRecords = ModelRecords(
        looks.record(File(extractedDirectory(modelId), UnpackedStamp.FILE_NAME)),
        looks.record(File(directoryFor(modelId), VERIFIED_FILE)),
    )

    /**
     * The digest of the archive the installed copy of [modelId] was unpacked from, in lower case. Null means it is
     * not known: nothing is installed, or no load has written a stamp yet for a copy installed without one.
     */
    fun installedDigest(modelId: String): String? = readStamp(modelId)?.archiveDigest

    /**
     * Writes [stamp] as the stamp file of the unpacked directory of [modelId]. An IOException
     * is thrown to the caller, as [markVerified] does. An unsafe id does nothing.
     */
    internal fun writeStamp(modelId: String, stamp: UnpackedStamp) {
        if (isSafeName(modelId)) writeStampInto(extractedDirectory(modelId), stamp)
    }

    /** The same into the unpacked directory [files] of a copy under construction. */
    internal fun writeStampInto(files: File, stamp: UnpackedStamp) {
        val temp = File(files, UnpackedStamp.FILE_NAME + TEMP_SUFFIX)
        try {
            temp.writeText(stamp.encode())
            sync(temp)
            beforeMove(temp)
            Files.move(temp.toPath(), File(files, UnpackedStamp.FILE_NAME).toPath(), StandardCopyOption.ATOMIC_MOVE)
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

    /** The archive an earlier version of the app moved aside during a re-install: `<root>/.staging/<id>.backup`. */
    internal fun backupFile(modelId: String): File = swap.backup(modelId)
}
