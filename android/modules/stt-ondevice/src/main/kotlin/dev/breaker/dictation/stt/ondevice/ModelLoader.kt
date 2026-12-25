package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelFamily
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import java.io.IOException

/**
 * The port the engine depends on: load a model by id.
 *
 * A `fun interface` so tests can implement it directly without subclassing;
 * the engine only needs `load(modelId)`.
 */
fun interface ModelLoaderPort {
    fun load(modelId: String): ModelLoader.LoadResult
}

/**
 * Loads a verified model from the local store and creates a recognizer.
 *
 * A load trusts the unpacked files through the install stamp (see [UnpackedStamp]):
 * sizes and modified times decide, and the four files are hashed only when a
 * modified time differs. A changed file is deleted and refused before the engine
 * opens. The stamp is the pin of the installed copy, so a pin that changed in the
 * registry since never costs a model.
 *
 * Without a stamp that can be used the archive is judged once: by the registry pin
 * (sha256 and byte size), then by the digest it was checked with at its install. One
 * proof is enough to load. Only an archive that is neither is deleted, and only when
 * no record of the copy was there: a record that cannot be read, is empty or damaged
 * leaves the question open. Nothing is deleted unless it was seen to be bad.
 * A `.checksums` file left in an installed model's folder by an earlier version
 * is never read and never blocks a load, so an update keeps installed models
 * working; the file is ignored, not deleted.
 *
 * The family check lives here - there is no separate catalogue type. Only
 * [ModelFamily.SHERPA_ONNX] models are accepted; other families are refused.
 */
class ModelLoader(
    private val store: LocalModelStore,
    private val factory: SherpaRecognizerFactory = UnavailableRecognizerFactory,
    /** Resolves a model id to its registry entry; the real registry by default, a test hands in its own. */
    private val lookup: (String) -> ModelEntry? = ModelRegistry::byId,
    /** Receives the technical text of each refusal (id, family, exception text, check result); the default drops it. */
    private val debug: ModelDebugSink = NoDebugSink,
    /** The archive check. The default is the real one; a test may replace it to count calls. */
    private val verify: (File, String, Long) -> ModelIntegrity.Verdict =
        { file, pin, expectedBytes -> ModelIntegrity.verify(file, pin, expectedBytes) },
    /** Digests one file, unpacked or the archive. The default is the real hash; a test may replace it. */
    private val digestOf: (File) -> String? = ModelIntegrity::sha256,
    /** Gives the entry an unpack profile comes from; the real registry, whatever [lookup] returns. */
    private val profileLookup: (String) -> ModelEntry? = ModelRegistry::byId,
) : ModelLoaderPort {

    /**
     * The outcome of a load attempt.
     */
    sealed class LoadResult {
        /** The model is loaded and [recognizer] is ready to decode. */
        data class Ready(val model: SherpaModel, val recognizer: SherpaRecognizer) : LoadResult()

        /**
         * The load was refused; [refusal] categorises why. [detail] is a fixed
         * sentence for the user; the technical text goes to the debug sink.
         *
         * @property leftOnDisk true when the model had to be deleted and the
         *   delete failed, so a rejected file is still on disk.
         */
        data class Refused(
            val refusal: Refusal,
            val detail: String,
            val family: ModelFamily? = null,
            val leftOnDisk: Boolean = false,
        ) : LoadResult()

        /** True when the model is ready. */
        val isReady: Boolean get() = this is Ready
    }

    /**
     * Why a load was refused.
     */
    enum class Refusal {
        /** The model id is not in the registry. */
        UNKNOWN_MODEL,

        /** The model is not a sherpa-onnx model. */
        WRONG_FAMILY,

        /** The model is not installed. */
        NOT_INSTALLED,

        /**
         * The archive is neither the pinned one nor the one that was installed, and it was
         * deleted; when the delete failed, [LoadResult.Refused.leftOnDisk] is true.
         */
        VERIFICATION_REFUSED,

        /** The engine could not be initialised for this model, or a file of it could not be read; nothing is deleted. */
        ENGINE_UNUSABLE,
    }

    /**
     * Load the model with [modelId] from the local store.
     *
     * The order is: registry lookup, family check, install check, archive
     * verification, unpacked-files check, engine creation. Each step has its own
     * refusal with a fixed sentence from [ModelMessages]; the technical text goes to
     * the debug sink. When the delete of a bad model fails, the sentence says so and
     * [LoadResult.Refused.leftOnDisk] is true.
     *
     * An install can swap a new copy in while this load judges or opens the old
     * one. What was read of the old copy says nothing about the new one, so nothing
     * is deleted or recorded then, and the load starts once more.
     *
     * A verified archive whose unpacked files are missing is refused as
     * [Refusal.NOT_INSTALLED] and kept: installing again unpacks it.
     *
     * @return [LoadResult.Ready] on success, [LoadResult.Refused] otherwise.
     */
    override fun load(modelId: String): LoadResult {
        repeat(ATTEMPTS) {
            store.recoverSwap(modelId)
            val seen = store.swap.swaps(modelId)
            val result = loadCopy(modelId, seen)
            if (store.swap.swaps(modelId) == seen) return result
            (result as? LoadResult.Ready)?.recognizer?.release()
        }
        return refuseKept("model '$modelId' was replaced again while it was loading")
    }

    /** Loads the copy installed after [seen] swaps; nothing of another copy is deleted or recorded. */
    private fun loadCopy(modelId: String, seen: Int): LoadResult {
        // Step 1: registry lookup
        val entry = lookup(modelId)
            ?: return refuse(
                Refusal.UNKNOWN_MODEL,
                ModelMessages.MODEL_UNKNOWN,
                "no model registered as '$modelId'",
            )

        // Step 2: family check
        if (entry.family != ModelFamily.SHERPA_ONNX) {
            return refuse(
                Refusal.WRONG_FAMILY,
                ModelMessages.MODEL_WRONG_FAMILY,
                "model '$modelId' is ${entry.family.name}, not SHERPA_ONNX",
                entry.family,
            )
        }

        // Step 3: install check
        val installed = store.recoverSwap(modelId)
            ?: return refuseKept("it is not known now whether model '$modelId' is installed")
        if (!installed) return notInstalled("model '$modelId' is not installed")

        // Step 4: the unpacked files and the archive digest. An install stamp
        // decides by sizes and modified times, so the archive is not hashed.
        // Without one that can be used, the archive is judged here, once, and the
        // stamp is written new in step 4b, so that the next load hashes nothing.
        val profile = ExtractionProfiles.forModel(modelId, profileLookup)
        val records = store.records(modelId)
        val stamp = records.stamp
        val digest: String
        if (stamp != null && profile != null && stamp.isFor(profile.files)) {
            if (!store.hasUnpackedFiles(modelId)) return notInstalled("model '$modelId' has no unpacked files")
            stampRefusal(modelId, stamp, seen)?.let { return it }
            digest = stamp.archiveDigest
        } else {
            val verdict = judgeArchive(modelId, entry, records)
            val reason = (verdict as? ModelIntegrity.Verdict.Refused)?.refusal
            // Only a wrong size or a wrong digest says that an archive is bad. Every other answer keeps the model, and one
            // that nothing can prove any more is called missing, so that the app offers its download.
            if (reason != null && reason !in PROVES_BAD) {
                val technical = "the archive could not be judged (${reason.name})"
                return if (store.isUnprovable(modelId, entry.sizeBytes)) notInstalled(technical) else refuseKept(technical)
            }
            if (verdict is ModelIntegrity.Verdict.Refused) {
                val removed = store.delete(modelId, seen)
                return refuse(
                    Refusal.VERIFICATION_REFUSED,
                    if (removed) ModelMessages.CHECK_FAILED_DELETED else ModelMessages.CHECK_FAILED_NOT_DELETED,
                    "${verdict.refusal.name}: ${verdict.detail}",
                    leftOnDisk = !removed,
                )
            }
            digest = (verdict as ModelIntegrity.Verdict.Verified).digest

            // Step 4b: the engine opens the unpacked files, not the archive. A
            // verified archive without them is kept: installing again unpacks it.
            // This comes after the archive check, so a tampered archive is still
            // deleted first. The stamp is written only after both passed.
            if (!store.hasUnpackedFiles(modelId)) return notInstalled("model '$modelId' is verified but has no unpacked files")
            writeFirstStamp(modelId, profile, digest, seen)
        }

        // Step 5: engine creation. Any Exception from the factory is a refusal; a
        // native library that fails to link arrives as one too. An OutOfMemoryError
        // is refused the same way. Any other Error must reach the caller.
        val model = SherpaModel(modelId, store.extractedDirectory(modelId), digest)
        val recognizer: SherpaRecognizer = try {
            factory.create(model)
        } catch (e: Exception) {
            return refuseKept("engine failed: ${e.message}")
        } catch (e: OutOfMemoryError) {
            return refuseKept("engine failed: out of memory")
        }

        return LoadResult.Ready(model, recognizer)
    }

    /**
     * Builds a refusal whose [LoadResult.Refused.detail] is the fixed
     * [userDetail] and sends the [technical] text to the debug sink, once. When
     * [leftOnDisk] is true the sink text also says the delete failed.
     */
    private fun refuse(
        refusal: Refusal,
        userDetail: String,
        technical: String,
        family: ModelFamily? = null,
        leftOnDisk: Boolean = false,
    ): LoadResult.Refused {
        val note = if (leftOnDisk) "; delete failed" else ""
        debug.debug("${refusal.name}: $technical$note")
        return LoadResult.Refused(refusal, userDetail, family, leftOnDisk)
    }

    /** The refusal when the model or its unpacked files are not there, or one file was found changed. */
    private fun notInstalled(technical: String, leftOnDisk: Boolean = false): LoadResult.Refused =
        refuse(Refusal.NOT_INSTALLED, ModelMessages.MODEL_NOT_INSTALLED, technical, leftOnDisk = leftOnDisk)

    /** The refusal that deletes nothing: the engine did not start, or it could not be seen whether the model is good. */
    private fun refuseKept(technical: String): LoadResult.Refused =
        refuse(Refusal.ENGINE_UNUSABLE, ModelMessages.ENGINE_COULD_NOT_START, technical)

    /**
     * The verdict on an installed archive whose stamp cannot be used: the check against the pin of [entry] and, when
     * that fails, against the digests its own records hold. They were written when this archive was checked at its
     * install, so an archive that still has one of them is the one that was installed, whatever the registry pins now.
     * When nothing proves it and a record was there that says nothing, the answer is "unreadable", never "bad".
     * This is deliberately the single place that decision is made.
     */
    private fun judgeArchive(modelId: String, entry: ModelEntry, records: ModelRecords): ModelIntegrity.Verdict {
        val archive = store.archiveFile(modelId)
        val pinned = verify(archive, entry.sha256, entry.sizeBytes)
        if (pinned is ModelIntegrity.Verdict.Verified) return pinned
        if (records.digests.isNotEmpty()) {
            val actual = digestOf(archive) ?: return unreadable("the archive could not be read")
            if (actual in records.digests) return ModelIntegrity.Verdict.Verified(actual)
        }
        return if (records.leaveOpen) unreadable("a record of the installed copy cannot be used") else pinned
    }

    private fun unreadable(detail: String) = ModelIntegrity.Verdict.Refused(ModelIntegrity.Refusal.DIGEST_UNREADABLE, detail)

    /**
     * The stamp path of step 4: null when the unpacked files pass, else the
     * refusal. Sizes and modified times decide without hashing. When only the
     * modified times differ, the four files are hashed against the recorded
     * digests (never the archive), and a stamp that still matches is refreshed.
     */
    private fun stampRefusal(modelId: String, stamp: UnpackedStamp, seen: Int): LoadResult.Refused? {
        val directory = store.extractedDirectory(modelId)
        return when (val check = stamp.check(directory, store.looks)) {
            is UnpackedStamp.Check.Mismatch ->
                if (check.seen) {
                    refuseUnpacked(modelId, check.name, "an unpacked file changed since install (${check.name})", seen)
                } else {
                    refuseKept("an unpacked file could not be looked at (${check.name})")
                }
            UnpackedStamp.Check.Match -> null
            UnpackedStamp.Check.NeedsHash -> {
                var unread = false
                val bad = stamp.hashesMatch(directory) { file -> digestOf(file).also { unread = it == null } }
                if (unread) return refuseKept("an unpacked file could not be read ($bad)")
                if (bad != null) {
                    return refuseUnpacked(modelId, bad, "an unpacked file does not match its recorded digest ($bad)", seen)
                }
                refreshStamp(modelId, stamp, directory, seen)
                null
            }
        }
    }

    /** Deletes the one unpacked file that failed and builds the refusal; the file stays only when the delete failed. */
    private fun refuseUnpacked(modelId: String, name: String, technical: String, seen: Int): LoadResult.Refused {
        val removed = store.swap.ifSame(modelId, seen) { store.deleteUnpackedFile(modelId, name) } ?: false
        return notInstalled(technical, leftOnDisk = !removed)
    }

    /** Rewrites the stamp with the current modified times; a failed write costs only the refresh. */
    private fun refreshStamp(modelId: String, stamp: UnpackedStamp, directory: File, seen: Int) {
        stamp.refreshed(directory)?.let {
            try {
                store.swap.ifSame(modelId, seen) { store.writeStamp(modelId, it) }
            } catch (e: IOException) {
                debug.debug("could not refresh the unpacked-file stamp")
            }
        }
    }

    /**
     * The missing-stamp path, after the archive verified and the unpacked files
     * were found: writes a stamp from the files as they are. A failed measure or
     * write costs only the stamp; it never fails the load.
     */
    private fun writeFirstStamp(modelId: String, profile: ExtractionProfile?, digest: String, seen: Int) {
        val directory = store.extractedDirectory(modelId)
        val fresh = profile?.let { UnpackedStamp.measure(directory, it.files, digest, digestOf) } ?: return
        try {
            store.swap.ifSame(modelId, seen) { store.writeStamp(modelId, fresh) }
        } catch (e: IOException) {
            debug.debug("could not write the unpacked-file stamp")
        }
    }

    private companion object {
        /** A load that was overtaken by a swap starts once more, and only once. */
        const val ATTEMPTS = 2

        /** The answers of the archive check that were seen to say the bytes are not the right ones. */
        val PROVES_BAD = setOf(ModelIntegrity.Refusal.SIZE_MISMATCH, ModelIntegrity.Refusal.PIN_MISMATCH)
    }
}
