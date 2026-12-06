package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import java.io.IOException

/**
 * Installs a model from the registry into the local store.
 *
 * The archive is checked against the registry entry's own pin: its sha256 and
 * its byte size. The install makes exactly one request, for the model archive;
 * it never asks for upstream's checksum list, so nothing on upstream's side
 * can fail an install (see [ModelIntegrity]).
 *
 * The flow exists to hold one property: a partially written or unverified
 * archive is never visible to the loader: bytes are verified in staging, moved,
 * and verified once more where they will be read. Every failure path deletes what it wrote.
 *
 * A download that fails verification is deleted at once rather than kept: it will
 * not pass on the next attempt, which downloads it fresh.
 *
 * After the second check the archive is unpacked into the few files the engine
 * opens (see [ModelExtractor]). The install result is Installed only once that
 * has finished. Last of all the four unpacked files are measured and their stamp
 * (see [UnpackedStamp]) is written, so a refused install never leaves one. The
 * store's isInstalled answers for the archive alone, and the loader answers not installed
 * when the unpacked files are missing. An archive that cannot be unpacked is deleted with the
 * rest of the model, and the refusal says whether the archive was at fault, the phone was, or the
 * space ran out. A model with no unpack profile is refused before anything is downloaded.
 *
 * When a delete on a refusal path fails, the refusal is kept, its sentence says
 * that the file could not be deleted, and [InstallResult.Refused.leftOnDisk] is
 * true.
 *
 * A refusal carries one fixed sentence from [ModelMessages] for the user. The
 * technical text (paths, exception messages, fetch reasons, the integrity
 * verdict) goes to [debug] instead and never reaches the user.
 */
class ModelInstaller(
    private val store: LocalModelStore,
    private val fetcher: ModelFetcher,
    private val debug: ModelDebugSink = NoDebugSink,
    private val extractor: ModelExtractor = ModelExtractor(),
    private val digestOf: (File) -> String? = ModelIntegrity::sha256,
    /** Free bytes on the volume holding a directory. The default asks the file system; a test may replace it. */
    private val usableSpace: (File) -> Long = { it.usableSpace },
    /** Resolves a model id to its registry entry, which gives the unpack profile; the real registry by default. */
    private val lookup: (String) -> ModelEntry? = ModelRegistry::byId,
    /** Polled by the fetcher while the model downloads; the default never cancels an install. A caller hands in a supplier that answers true once. */
    private val cancelled: () -> Boolean = { false },
    /** Deletes a stale partial in the sweep; the default asks the file system. A test may force a failure. */
    private val sweepDelete: (File) -> Boolean = { it.delete() },
) {

    /**
     * The outcome of an install attempt.
     */
    sealed class InstallResult {
        /** The model was installed and verified; [digest] is the verified SHA-256. */
        data class Installed(val modelId: String, val digest: String, val stampFailed: Boolean = false) : InstallResult()

        /**
         * The install was refused; [refusal] categorises why. [detail] is a
         * fixed sentence for the user; the technical text goes to the debug sink.
         *
         * @property leftOnDisk true when the download or model had to be deleted
         *   and the delete failed, so a rejected file is still on disk.
         */
        data class Refused(
            val refusal: Refusal,
            val detail: String,
            val leftOnDisk: Boolean = false,
        ) : InstallResult()

        /** True when the model was installed. */
        val isInstalled: Boolean get() = this is Installed
    }

    /**
     * Why an install was refused.
     */
    enum class Refusal {
        /** The model archive could not be fetched. */
        FETCH_FAILED,

        /** The staged archive failed integrity verification (its size or its sha256 is not the registry pin). */
        DIGEST_REFUSED,

        /** The model directory could not be created. */
        STAGING_FAILED,

        /** The staged archive could not be moved to its final location. */
        MOVE_FAILED,

        /** The model has no unpack profile, so it can never be unpacked; refused before any download. */
        UNSUPPORTED_MODEL,

        /** The archive is unsafe or damaged and was not unpacked; the model was deleted. */
        EXTRACT_REFUSED,

        /** The phone could not unpack the archive (a write, the final move, or an archive over the profile's bounds); the model was deleted. */
        EXTRACT_FAILED,

        /**
         * There was not enough free space on the phone to download the archive or
         * to unpack it; nothing usable is left installed.
         */
        NO_SPACE,
    }

    /**
     * Install [entry] into the local store.
     *
     * Each step has its own refusal category so the caller can distinguish
     * a network failure from a verification failure from a filesystem failure.
     *
     * [onProgress] receives the progress of the model fetch. A RuntimeException thrown by it is swallowed: the
     * first one is logged to the debug sink by class name, and the download goes on.
     *
     * @return [InstallResult.Installed] on success, [InstallResult.Refused] otherwise.
     */
    fun install(
        entry: ModelEntry,
        onProgress: (received: Long, total: Long) -> Unit = { _, _ -> },
    ): InstallResult {
        // Step 0: ensure the staging directory exists before any fetch.
        // A path that exists but is not a directory cannot receive the staged
        // files, and must be refused here rather than letting a write into it
        // throw later.
        val stagingDir = store.stagingDirectory()
        if (stagingDir.exists() && !stagingDir.isDirectory) {
            return refuse(Refusal.STAGING_FAILED, ModelMessages.SAVE_FAILED, "not a directory: ${stagingDir.absolutePath}")
        }
        if (!stagingDir.exists() && !stagingDir.mkdirs()) {
            return refuse(Refusal.STAGING_FAILED, ModelMessages.SAVE_FAILED, "cannot create ${stagingDir.absolutePath}")
        }

        // Step 0b: a model with no unpack profile can never be unpacked, so it is
        // refused before anything is downloaded.
        val profile = profileOf(entry, lookup)
        if (profile == null) {
            return refuse(Refusal.UNSUPPORTED_MODEL, ModelMessages.MODEL_WRONG_FAMILY, "no unpack profile for '${entry.id}'")
        }

        // Step 1: the free-space check, before any byte is fetched (see freeSpaceRefusal).
        val spaceRefusal = freeSpaceRefusal(
            stagingDir,
            entry,
            profile.limits.maxWrittenBytes,
            usableSpace,
            sweepDelete,
            debug,
        )
        if (spaceRefusal != null) return spaceRefusal

        // The progress callback is guarded: a RuntimeException from it is logged
        // once by class name, and the download goes on.
        var failureLogged = false
        val guarded: (Long, Long) -> Unit = { received, total ->
            try {
                onProgress(received, total)
            } catch (e: RuntimeException) {
                if (!failureLogged) {
                    failureLogged = true
                    debug.debug("progress listener failed: " + e.javaClass.simpleName)
                }
            }
        }

        // Step 2: fetch model archive. A write into staging that throws is a staging failure, not a
        // network one (a network failure comes back as Result.Failed), and a no-space failure is told apart.
        val modelResult = try {
            fetcher.fetchModel(entry, stagingDir, guarded, cancelled)
        } catch (e: NoSpaceException) {
            return refuseFetchNoSpace(stagingDir, e)
        } catch (e: IOException) {
            return refuse(
                Refusal.STAGING_FAILED,
                ModelMessages.SAVE_FAILED,
                "cannot write into ${stagingDir.absolutePath}: ${e.message}",
            )
        }
        if (modelResult is ModelFetcher.Result.Failed) {
            return refuse(Refusal.FETCH_FAILED, ModelMessages.MODEL_DOWNLOAD_FAILED, modelResult.reason)
        }
        val staged = (modelResult as ModelFetcher.Result.Fetched).file

        // Step 3: verify in staging
        val stagingVerdict = ModelIntegrity.verify(staged, entry.sha256, entry.sizeBytes)
        if (stagingVerdict is ModelIntegrity.Verdict.Refused) {
            ResumeState.dropMeta(staged) // a resumed file that fails the check is never resumed again
            val removed = store.discardFailedDownload(staged)
            return refuse(
                Refusal.DIGEST_REFUSED,
                ModelMessages.DOWNLOAD_FAILED_CHECK,
                "${stagingVerdict.refusal.name}: ${stagingVerdict.detail}",
                leftOnDisk = !removed,
                sentenceIfLeft = ModelMessages.DOWNLOAD_FAILED_CHECK_NOT_DELETED,
            )
        }
        val digest = (stagingVerdict as ModelIntegrity.Verdict.Verified).digest

        // Step 4: create model directory
        val modelDir = store.directoryFor(entry.id)
        if (!modelDir.mkdirs() && !modelDir.isDirectory) {
            val removed = store.discardFailedDownload(staged)
            return refuse(
                Refusal.STAGING_FAILED,
                ModelMessages.SAVE_FAILED,
                "cannot create ${modelDir.absolutePath}",
                leftOnDisk = !removed,
            )
        }

        // Step 5: move staged archive to final location
        val archiveFile = store.archiveFile(entry.id)
        // A directory at the archive path is a corrupt state. delete() would
        // silently remove an EMPTY directory and let the install "succeed"
        // into a broken store, so refuse a non-file destination instead.
        if (archiveFile.exists() && !archiveFile.isFile) {
            val removed = store.discardFailedDownload(staged)
            return refuse(
                Refusal.MOVE_FAILED,
                ModelMessages.SAVE_FAILED,
                "destination is not a file: ${archiveFile.absolutePath}",
                leftOnDisk = !removed,
            )
        }
        // OPTION B: rename the old archive aside to a backup, move the staged
        // archive in, and only then remove the old unpacked files. If the
        // staged move fails, restore the backup so the previous model stays
        // whole. If the removal fails, the backup restores the previous
        // ARCHIVE only: remove is deleteRecursively, so a part-way failure
        // leaves files/ partly removed and the loader answers not-installed
        // until a re-install heals it.
        store.removeStaleBackup(entry.id)
        if (archiveFile.exists() && !archiveFile.renameTo(store.backupFile(entry.id))) {
            val removed = store.discardFailedDownload(staged)
            return refuse(
                Refusal.MOVE_FAILED,
                ModelMessages.SAVE_FAILED,
                "cannot move the earlier archive aside of '${entry.id}'",
                leftOnDisk = !removed,
            )
        }
        if (!staged.renameTo(archiveFile)) {
            // The staged move failed: put the old archive back so the
            // previous model is still usable.
            store.restoreBackup(entry.id)
            val removed = store.discardFailedDownload(staged)
            return refuse(
                Refusal.MOVE_FAILED,
                ModelMessages.SAVE_FAILED,
                "cannot move ${staged.absolutePath} to ${archiveFile.absolutePath}",
                leftOnDisk = !removed,
            )
        }
        // The staged archive is in place. Remove the old unpacked files: they
        // must not outlive the archive they came from. If this fails, the new
        // archive goes back to the staging path and the backup restores the
        // previous ARCHIVE. It does not restore files the removal already
        // deleted: a part-way failure leaves files/ partly removed, so the
        // loader answers not-installed until a re-install heals it.
        if (!store.removeExtracted(entry.id)) {
            // The destination must be empty before the backup is renamed back:
            // renameTo onto an existing target fails on some file systems.
            archiveFile.renameTo(staged)
            store.restoreBackup(entry.id)
            val removed = store.discardFailedDownload(staged)
            return refuse(
                Refusal.MOVE_FAILED,
                ModelMessages.SAVE_FAILED,
                "cannot remove the earlier unpacked files of '${entry.id}'",
                leftOnDisk = !removed,
            )
        }
        // The old archive is no longer needed; drop the backup. A leftover
        // backup from a crash is removed at the next install of this model.
        store.discardFailedDownload(store.backupFile(entry.id))

        // Step 6: verify at final location
        // Repeats the step 3 staging check (size and sha256) on the same bytes as defence in depth.
        val finalVerdict = ModelIntegrity.verify(archiveFile, entry.sha256, entry.sizeBytes)
        if (finalVerdict is ModelIntegrity.Verdict.Refused) {
            val removed = store.delete(entry.id)
            return refuse(
                Refusal.DIGEST_REFUSED,
                ModelMessages.DOWNLOAD_FAILED_CHECK,
                "${finalVerdict.refusal.name}: ${finalVerdict.detail}",
                leftOnDisk = !removed,
                sentenceIfLeft = ModelMessages.DOWNLOAD_FAILED_CHECK_NOT_DELETED,
            )
        }

        // Step 7: mark verified. A write failure here is
        // the same staging-write shape as step 2 - return it, never let it
        // escape. The archive is deleted so a model that cannot record its
        // provenance is not left looking installed.
        try {
            store.markVerified(entry.id, digest)
        } catch (e: IOException) {
            val removed = store.delete(entry.id)
            return refuse(
                Refusal.STAGING_FAILED,
                ModelMessages.SAVE_FAILED,
                "cannot record model metadata: ${e.message}",
                leftOnDisk = !removed,
            )
        }

        // Step 8: unpack, then record the stamp. Only now is the model complete: the
        // archive has been verified twice, its metadata is recorded, and its files
        // appear in one move. The stamp is recorded last, from the unpacked files as
        // they are now, and only after a successful unpack. A refusal deletes the
        // whole model so nothing half-installed stays.
        // The profile resolved in step 0b goes down to the extractor; neither it nor the store looks the id up again.
        val work = store.extractionWorkDirectory(entry.id)
        return when (val unpacked = extractor.extract(archiveFile, profile, work, store.extractedDirectory(entry.id))) {
            is ExtractionOutcome.Extracted -> recordStamp(entry, digest, profile)
            is ExtractionOutcome.Rejected -> refuseUnpack(entry.id, unpacked)
        }
    }

    /**
     * Measures the four unpacked files of [entry] and writes their stamp, then reports the
     * install as Installed. When a file cannot be measured or the stamp cannot be written, the
     * model is KEPT: the install reports Installed with [stampFailed] true, writes one debug
     * line, and never refuses or deletes. The loader retries the stamp on the next start.
     */
    private fun recordStamp(entry: ModelEntry, digest: String, profile: ExtractionProfile): InstallResult {
        val directory = store.extractedDirectory(entry.id)
        val stamp = UnpackedStamp.measure(directory, profile.files, digest, digestOf)
        val written = stamp != null && try {
            store.writeStamp(entry.id, stamp)
            true
        } catch (e: IOException) {
            false
        }
        if (!written) {
            debug.debug("could not record the unpacked-file stamp for '${entry.id}'")
            return InstallResult.Installed(entry.id, digest, stampFailed = true)
        }
        return InstallResult.Installed(entry.id, digest)
    }

    /**
     * Delete the whole model after [rejected] and refuse with the category and
     * sentence that match who was at fault: the archive, the phone, or the space.
     */
    private fun refuseUnpack(modelId: String, rejected: ExtractionOutcome.Rejected): InstallResult.Refused {
        val removed = store.delete(modelId)
        val (refusal, sentence) = unpackRefusalFor(rejected.reason)
        return refuse(refusal, sentence, "${rejected.reason.name}: ${rejected.detail}", leftOnDisk = !removed)
    }

    /**
     * Refuse a fetch that stopped on the free-space check. The check runs before
     * any byte is written, so the fetch left no partial file behind.
     */
    private fun refuseFetchNoSpace(stagingDir: File, e: NoSpaceException): InstallResult.Refused = refuse(
        Refusal.NO_SPACE,
        ModelMessages.DOWNLOAD_NO_SPACE,
        "not enough free space to fetch into ${stagingDir.absolutePath}: ${e.message}",
    )

    /**
     * Build a refusal through [refuseInstall]: [userSentence] is what the result carries,
     * [technical] goes to the debug sink once, before the result is returned.
     */
    private fun refuse(
        refusal: Refusal,
        userSentence: String,
        technical: String,
        leftOnDisk: Boolean = false,
        sentenceIfLeft: String = userSentence + ModelMessages.COULD_NOT_DELETE,
    ): InstallResult.Refused =
        refuseInstall(debug, refusal, userSentence, technical, leftOnDisk, sentenceIfLeft)
}
