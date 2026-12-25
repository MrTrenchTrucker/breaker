package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import java.io.IOException

/**
 * Installs a model from the registry into the local store.
 *
 * The archive is checked against the pin the entry carries: its sha256 and
 * its byte size. The install makes exactly one request, for the model archive;
 * it never asks for upstream's checksum list, so nothing on upstream's side
 * can fail an install (see [ModelIntegrity]).
 *
 * The flow exists to hold two properties. A partially written or unverified
 * model is never visible to the loader, and an installed model stays usable until
 * the new one is whole. So the new copy is built beside it in staging: the archive
 * is verified, moved into the new model folder and verified once more, unpacked
 * into the few files the engine opens (see [ModelExtractor]), and last of all
 * their stamp (see [UnpackedStamp]) is written. Only then the two change places
 * (see [ModelSwap]). Every failure before that deletes the new copy and leaves the
 * installed one alone.
 *
 * A download that fails verification is deleted at once rather than kept: it will
 * not pass on the next attempt, which downloads it fresh. A refused unpack says whether
 * the archive was at fault, the phone was, or the space ran out. A model with no unpack
 * profile is refused before anything is downloaded.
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
        data class Installed(val modelId: String, val digest: String) : InstallResult()

        /**
         * The install was refused; [refusal] categorises why. [detail] is a
         * fixed sentence for the user; the technical text goes to the debug sink.
         *
         * @property leftOnDisk true when the download or the new copy had to be deleted
         *   and the delete failed, so a rejected file is still on disk.
         * @property waitMinutes minutes until the source takes requests again; set only with [Refusal.SOURCE_BUSY].
         */
        data class Refused(
            val refusal: Refusal,
            val detail: String,
            val leftOnDisk: Boolean = false,
            val waitMinutes: Int? = null,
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

        /** The staged archive failed integrity verification (its size or its sha256 is not the pin). */
        DIGEST_REFUSED,

        /** Something could not be written in staging: a folder, the download or the verified marker. */
        STAGING_FAILED,

        /** The archive could not be moved into the new copy, or the new copy into its place. */
        MOVE_FAILED,

        /** The model has no unpack profile, so it can never be unpacked; refused before any download. */
        UNSUPPORTED_MODEL,

        /** The archive is unsafe or damaged and was not unpacked. */
        EXTRACT_REFUSED,

        /** The phone could not unpack the archive (a write, the final move, or an archive over the profile's bounds). */
        EXTRACT_FAILED,

        /**
         * There was not enough free space on the phone to download the archive or
         * to unpack it.
         */
        NO_SPACE,

        /** The source takes no more requests for now; a partial download is kept for the next try. */
        SOURCE_BUSY,

        /** The record of the unpacked files could not be written, so the new copy was thrown away. */
        STAMP_WRITE_FAILED,
    }

    /**
     * Install [entry] into the local store. Its address, digest and size are those of the source that was chosen.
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

        // Step 1: what an earlier install left in staging goes, so that its room counts, then the free-space check,
        // before any byte is fetched (see freeSpaceRefusal). The installed copy stays until the end, so its room does
        // not count.
        if (!store.swap.prepare(entry.id)) {
            val technical = "cannot tell whether '${entry.id}' is installed, or cannot bring the waiting copy home"
            return refuse(Refusal.MOVE_FAILED, ModelMessages.SAVE_FAILED, technical)
        }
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
        if (modelResult is ModelFetcher.Result.Busy) return refuseBusy(debug, entry, modelResult.waitMinutes)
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

        // Step 4: build the new copy beside the installed one. The checks come first and touch nothing.
        val home = store.directoryFor(entry.id)
        val archive = store.archiveFile(entry.id)
        if (home.exists() && !home.isDirectory) {
            return discardStaged(staged, Refusal.STAGING_FAILED, "cannot create ${home.absolutePath}")
        }
        // Something else than a file at the archive path is a corrupt state that a swap would hide.
        if (archive.exists() && !archive.isFile) {
            return discardStaged(staged, Refusal.MOVE_FAILED, "destination is not a file: ${archive.absolutePath}")
        }
        val next = store.swap.next(entry.id)
        if (!next.mkdirs()) return discardStaged(staged, Refusal.STAGING_FAILED, "cannot create ${next.absolutePath}")
        val refused = fillNext(next, staged, entry, digest, profile)
        if (refused != null) return refused

        // Step 5: the swap. An engine that has the old files open keeps reading them; the next load opens the new ones.
        if (!store.swap.swapIn(entry.id, digest)) {
            return discardNext(entry.id, Refusal.MOVE_FAILED, ModelMessages.SAVE_FAILED, "cannot swap the new copy of '${entry.id}' in")
        }
        store.swap.dropOld(entry.id)
        return InstallResult.Installed(entry.id, digest)
    }

    /**
     * Fills [next], the new model folder: the [staged] archive, checked once more where it will be read, the
     * verified marker, the unpacked files and, last, their stamp. Null means the copy is whole; a refusal has
     * deleted it.
     */
    private fun fillNext(next: File, staged: File, entry: ModelEntry, digest: String, profile: ExtractionProfile): InstallResult.Refused? {
        val archive = File(next, LocalModelStore.ARCHIVE_NAME)
        if (!staged.renameTo(archive)) {
            store.swap.dropNext(entry.id)
            return discardStaged(staged, Refusal.MOVE_FAILED, "cannot move ${staged.absolutePath} to ${archive.absolutePath}")
        }
        val verdict = ModelIntegrity.verify(archive, entry.sha256, entry.sizeBytes)
        if (verdict is ModelIntegrity.Verdict.Refused) {
            return discardNext(
                entry.id,
                Refusal.DIGEST_REFUSED,
                ModelMessages.DOWNLOAD_FAILED_CHECK,
                "${verdict.refusal.name}: ${verdict.detail}",
                sentenceIfLeft = ModelMessages.DOWNLOAD_FAILED_CHECK_NOT_DELETED,
            )
        }
        try {
            store.markStaged(next, digest)
        } catch (e: IOException) {
            val technical = "cannot record model metadata: ${e.message}"
            return discardNext(entry.id, Refusal.STAGING_FAILED, ModelMessages.SAVE_FAILED, technical)
        }
        val files = File(next, LocalModelStore.EXTRACTED_DIR)
        val unpacked = extractor.extract(archive, profile, store.extractionWorkDirectory(entry.id), files)
        if (unpacked is ExtractionOutcome.Rejected) {
            val (refusal, sentence) = unpackRefusalFor(unpacked.reason)
            return discardNext(entry.id, refusal, sentence, "${unpacked.reason.name}: ${unpacked.detail}")
        }
        if (!writeStamp(files, digest, profile)) {
            // A copy without a stamp would be judged by the registry pin at its next load, which can be another one.
            val technical = "could not record the unpacked-file stamp for '${entry.id}'"
            return discardNext(entry.id, Refusal.STAMP_WRITE_FAILED, ModelMessages.MODEL_DOWNLOAD_FAILED, technical)
        }
        return null
    }

    /** Measures the four unpacked files in [files] and writes their stamp; false when either fails. */
    private fun writeStamp(files: File, digest: String, profile: ExtractionProfile): Boolean {
        val stamp = UnpackedStamp.measure(files, profile.files, digest, digestOf) ?: return false
        return try {
            store.writeStampInto(files, stamp)
            true
        } catch (e: IOException) {
            false
        }
    }

    /** Refuses with the save sentence after deleting the [staged] download. */
    private fun discardStaged(staged: File, refusal: Refusal, technical: String): InstallResult.Refused =
        refuse(refusal, ModelMessages.SAVE_FAILED, technical, leftOnDisk = !store.discardFailedDownload(staged))

    /** Refuses after deleting the new copy of [modelId], the archive in it included. */
    private fun discardNext(
        modelId: String,
        refusal: Refusal,
        userSentence: String,
        technical: String,
        sentenceIfLeft: String = userSentence + ModelMessages.COULD_NOT_DELETE,
    ): InstallResult.Refused =
        refuse(refusal, userSentence, technical, leftOnDisk = !store.swap.dropNext(modelId), sentenceIfLeft = sentenceIfLeft)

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
