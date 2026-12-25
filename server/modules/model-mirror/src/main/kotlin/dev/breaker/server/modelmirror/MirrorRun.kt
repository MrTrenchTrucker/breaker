package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.nio.file.Path
import java.time.Duration

/**
 * One run over the mirror set, the entries one after the other, and one log line for each. The steps that talk to
 * the network or read an archive come in as functions: [list] the assets of a release, [download] an asset into a
 * file, [check] that file against the expected size, sha256 and entry.
 */
internal class MirrorRun(
    private val entries: List<ModelEntry>,
    private val store: MirrorStore,
    private val list: (String) -> List<UpstreamAsset>,
    private val download: (UpstreamAsset, Path) -> Unit,
    private val check: (Path, Long, String, ModelEntry) -> Unit,
    private val log: (String) -> Unit = ::println,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /** One upload of an asset: upstream gives another upload another id or another date. */
    private data class Upload(val id: Long, val size: Long, val updatedAt: String)

    private class Refusal(val reason: MirrorReason, val at: Long)

    // In memory only: after a restart a refused upload is looked at once more.
    private val refused = HashMap<Upload, Refusal>()

    /** Makes the manifest say what is on the volume; for the start of the process. */
    fun prepare() {
        if (store.setAsideUnreadable()) log(UNREADABLE)
        store.prepare()
    }

    fun run() {
        // Again before each run, for what happened to the volume since. When it fails, the entries that need the
        // volume say so.
        try {
            prepare()
        } catch (_: MirrorFailure) {
        }
        val listings = HashMap<String, Result<List<UpstreamAsset>>>()
        for (entry in entries) log("model-mirror ${entry.archiveName} ${line(entry, listings)}")
    }

    /** True while an entry has no published copy, so the next run comes sooner. */
    fun someEntryHasNoCopy(): Boolean = entries.any { store.current(it.archiveName) == null }

    private fun line(entry: ModelEntry, listings: MutableMap<String, Result<List<UpstreamAsset>>>): String =
        try {
            mirror(entry, listings).name
        } catch (failure: MirrorFailure) {
            val kept = try {
                store.current(entry.archiveName) != null
            } catch (_: MirrorFailure) {
                false
            }
            "${if (kept) MirrorOutcome.KEPT_OLD else MirrorOutcome.NONE_YET} ${failure.reason}"
        }

    private fun mirror(entry: ModelEntry, listings: MutableMap<String, Result<List<UpstreamAsset>>>): MirrorOutcome {
        // An entry with no release names nothing upstream, so nothing is asked.
        if (entry.release.isEmpty()) throw MirrorFailure(MirrorReason.UPSTREAM_NAME_MISSING)
        // One listing per release and run: a failed one is shared like a good one.
        val listing = listings.getOrPut(entry.release) {
            runCatching { step(MirrorReason.UPSTREAM_BAD_ANSWER) { list(entry.release) } }
        }.getOrThrow()
        return step(MirrorReason.STORE_FAILED) {
            val current = store.current(entry.archiveName)
            when (val choice = step(MirrorReason.UPSTREAM_BAD_ANSWER) { chooseAsset(entry, listing, current) }) {
                is AssetChoice.Unchanged -> MirrorOutcome.UNCHANGED
                is AssetChoice.SwapBack -> {
                    if (store.holds(choice.sha256, choice.asset.size)) {
                        store.swapBack(entry.archiveName, choice.sha256, choice.asset, choice.digestSource)
                    } else {
                        fetch(entry, AssetChoice.Fetch(choice.asset, choice.sha256, choice.digestSource))
                    }
                    MirrorOutcome.UPDATED
                }
                is AssetChoice.Fetch -> {
                    fetch(entry, choice)
                    if (current == null) MirrorOutcome.ADDED else MirrorOutcome.UPDATED
                }
            }
        }
    }

    private fun fetch(entry: ModelEntry, choice: AssetChoice.Fetch) {
        val asset = choice.asset
        val part = store.stagingFile(entry.archiveName)
        // First, so a wrong archive the volume holds is read once for an upload that is refused, not at every run.
        refuseAgain(asset)
        if (publishKept(entry, choice)) return
        if (store.usableSpace() < asset.size + SPARE_BYTES) throw MirrorFailure(MirrorReason.NO_SPACE)
        try {
            store.beginFetch(entry.archiveName)
            step(MirrorReason.DOWNLOAD_FAILED) { download(asset, part) }
            remembering(asset) {
                step(MirrorReason.UNPACK_REFUSED) { check(part, asset.size, choice.expectedSha256, entry) }
            }
            store.publish(part, copyOf(entry, choice))
        } catch (failure: Throwable) {
            // The reason of the step stands, also when clearing up fails; the next run clears up again.
            runCatching { store.abandonFetch(entry.archiveName) }
            throw failure
        }
    }

    /** After a lost manifest the volume can still hold the archive: it is checked like a new one and published. */
    private fun publishKept(entry: ModelEntry, choice: AssetChoice.Fetch): Boolean {
        if (!store.holds(choice.expectedSha256, choice.asset.size)) return false
        val kept = store.archiveFile(choice.expectedSha256)
        val passed = runCatching { check(kept, choice.asset.size, choice.expectedSha256, entry) }.isSuccess
        if (passed) store.publish(kept, copyOf(entry, choice))
        return passed
    }

    /** The same upload is the same bytes: within [REFUSAL_HOLDS] it gets the same answer without a download. */
    private fun refuseAgain(asset: UpstreamAsset) {
        refused.values.removeAll { nanoTime() - it.at >= REFUSAL_HOLDS.toNanos() }
        refused[uploadOf(asset)]?.let { throw MirrorFailure(it.reason) }
    }

    private inline fun remembering(asset: UpstreamAsset, action: () -> Unit) {
        try {
            action()
        } catch (failure: MirrorFailure) {
            // A part file that could not be read says nothing about the upload.
            if (failure.reason != MirrorReason.STORE_FAILED) refused[uploadOf(asset)] = Refusal(failure.reason, nanoTime())
            throw failure
        }
    }

    private fun uploadOf(asset: UpstreamAsset) = Upload(asset.id, asset.size, asset.updatedAt)

    // The store fills in the previous copy and the time.
    private fun copyOf(entry: ModelEntry, choice: AssetChoice.Fetch) = PublishedCopy(
        archiveName = entry.archiveName,
        sha256 = choice.expectedSha256,
        sizeBytes = choice.asset.size,
        previousSha256 = null,
        digestSource = choice.digestSource,
        upstreamRelease = entry.release,
        upstreamAssetId = choice.asset.id,
        upstreamUpdatedAt = choice.asset.updatedAt,
        fetchedAt = "",
    )

    // Anything a step throws that is not its own answer, an OutOfMemoryError of a library too, ends this entry only.
    private inline fun <T> step(otherwise: MirrorReason, action: () -> T): T =
        try {
            action()
        } catch (failure: MirrorFailure) {
            throw failure
        } catch (_: Throwable) {
            throw MirrorFailure(otherwise)
        }

    internal companion object {
        private const val UNREADABLE =
            "model-mirror manifest.json UNREADABLE: kept as manifest.json.unreadable, no archive is deleted"

        /** Kept free on the volume beside the archive that is downloaded. */
        const val SPARE_BYTES = 64L * 1024 * 1024

        /** How long an upload that was downloaded and refused is not downloaded again. */
        val REFUSAL_HOLDS: Duration = Duration.ofHours(24)

        /** The archives the server keeps: the hosted speech models, then the hosted keyword models. */
        fun mirrorSet(): List<ModelEntry> = (ModelRegistry.ALL + ModelRegistry.KEYWORD_MODELS).filter { it.hosted }
    }
}
