package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

internal val SMALL: ModelEntry = ModelRegistry.SMALL
internal val PARAKEET: ModelEntry = ModelRegistry.PARAKEET
internal val KEYWORD: ModelEntry = ModelRegistry.KWS_GIGASPEECH_3M

/** A clock a test sets by hand. */
internal class HandClock(var now: Instant = Instant.parse("2026-12-25T03:00:00.750Z")) : Clock() {
    override fun instant(): Instant = now

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this
}

/** The volume as a phone or the next process finds it: read from the disk, without the store. */
internal class Volume(val root: Path) {
    val manifestFile: Path = root.resolve("manifest.json")

    /** Where the text of a manifest goes that nobody can read. */
    val unreadableFile: Path = root.resolve("manifest.json.unreadable")

    fun text(): String = Files.readString(manifestFile)

    /** The text of `models`, byte for byte. */
    fun models(): String = text().substringAfter("\"models\":").substringBefore(",\"fetching\":")

    fun fetching(): String = text().substringAfter(",\"fetching\":").removeSuffix("}")

    fun archives(): Set<String> = names(root.resolve("archives"))

    /** The file of the archive that held [bytes] when it was published. */
    fun archive(bytes: ByteArray): Path = root.resolve("archives").resolve(archiveName(bytes))

    fun parts(): Set<String> = names(root.resolve(".staging"))

    private fun names(folder: Path): Set<String> =
        Files.newDirectoryStream(folder).use { files -> files.map { it.fileName.toString() }.toSet() }
}

internal fun archiveName(bytes: ByteArray): String = TarFixtures.sha256(bytes) + ".tar.bz2"

/**
 * Upstream and the archive check, in memory: what a release lists, the bytes behind each asset, and what the steps
 * throw. It counts what it is asked for.
 */
internal class ScriptedUpstream {
    private val listings = HashMap<String, List<UpstreamAsset>>()
    private val bodies = HashMap<Long, ByteArray>()

    /** The releases listed and the assets downloaded, in order. */
    val listed = ArrayList<String>()
    val downloaded = ArrayList<Long>()

    /** The files the check was given, in order. */
    val checked = ArrayList<Path>()

    var listingFailure: Throwable? = null
    var downloadFailure: Throwable? = null
    var checkFailure: Throwable? = null

    /** Runs when the part file is written and the download has not returned. */
    var whileDownloading: () -> Unit = {}

    /** Upstream now offers [bytes] under the archive name of [entry], in the place of what it offered before. */
    fun offer(entry: ModelEntry, id: Long, bytes: ByteArray, updatedAt: String = "2026-12-24T15:10:48Z") {
        val asset = UpstreamAsset(
            id = id,
            name = entry.archiveName,
            size = bytes.size.toLong(),
            digest = "sha256:" + TarFixtures.sha256(bytes),
            updatedAt = updatedAt,
            state = "uploaded",
        )
        listings[entry.release] = listings[entry.release].orEmpty().filter { it.name != asset.name } + asset
        bodies[id] = bytes
    }

    /** The release of [entry] stops listing its archive name. */
    fun withdraw(entry: ModelEntry) {
        listings[entry.release] = listings[entry.release].orEmpty().filter { it.name != entry.archiveName }
    }

    fun list(release: String): List<UpstreamAsset> {
        listed.add(release)
        listingFailure?.let { throw it }
        return listings[release].orEmpty()
    }

    fun download(asset: UpstreamAsset, target: Path) {
        downloaded.add(asset.id)
        Files.write(target, bodies.getValue(asset.id))
        whileDownloading()
        downloadFailure?.let { throw it }
    }

    fun check(file: Path, expectedSize: Long, expectedSha256: String, entry: ModelEntry) {
        checked.add(file)
        checkFailure?.let { throw it }
        val bytes = Files.readAllBytes(file)
        if (bytes.size.toLong() != expectedSize || TarFixtures.sha256(bytes) != expectedSha256) {
            throw AssertionError("the run hands the check of ${entry.id} something else than the asset")
        }
    }

    fun run(entries: List<ModelEntry>, store: MirrorStore, log: (String) -> Unit): MirrorRun =
        MirrorRun(entries, store, ::list, ::download, ::check, log)
}
