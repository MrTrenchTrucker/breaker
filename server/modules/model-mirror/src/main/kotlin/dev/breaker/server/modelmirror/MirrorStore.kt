package dev.breaker.server.modelmirror

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * The files of the volume under [root]: `manifest.json`, `archives/<sha256>.tar.bz2`, `.staging/<name>.part` and
 * `manifest.json.unreadable`, the newest manifest that could not be read.
 *
 * The published copies are read from the disk each time, so what this says is what a phone sees. The running
 * downloads are kept in memory and written with every manifest: a name that could not be taken out of the file is
 * gone with the next write, because a phone that reads it there waits for ever. Every method that touches the disk
 * throws [MirrorFailure] with [MirrorReason.STORE_FAILED] when it cannot do its work.
 */
internal class MirrorStore(
    private val root: Path,
    private val clock: Clock = Clock.systemUTC(),
    private val usable: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
    private val manifestFile = root.resolve("manifest.json")
    private val unreadableFile = root.resolve("manifest.json.unreadable")
    private val archives = root.resolve("archives")
    private val staging = root.resolve(".staging")
    private val running = sortedMapOf<String, String>()

    /**
     * Makes the folders, clears what a crash left behind and takes the items out of the manifest whose archive is gone
     * or has another size: a phone that finds such an item gets no model, one that finds none asks GitHub. No archive
     * is deleted, the previous one of such an item too: upstream can go back to it. Only for a moment in which no
     * download runs.
     */
    fun prepare(): Unit = storing {
        Files.createDirectories(archives)
        Files.createDirectories(staging)
        Files.newDirectoryStream(staging, "*.part").use { parts ->
            for (part in parts) Files.delete(part)
        }
        running.clear()
        val left = onDisk()
        if (left != null) {
            val models = left.models.filterNot(::isLost)
            if (left.fetching.isNotEmpty() || models.size < left.models.size) write(models)
        } else if (Files.exists(unreadableFile)) {
            // In the place of one that was set aside.
            write(emptyList())
        }
    }

    /**
     * Takes a manifest nobody can read out of the way and keeps its text, the newest one, beside it. True when there
     * was one. A phone that gets such a text has no other source; with an empty manifest or none it has.
     */
    fun setAsideUnreadable(): Boolean = storing {
        val unreadable = Files.exists(manifestFile) && onDisk() == null
        if (unreadable) Files.move(manifestFile, unreadableFile, ATOMIC_MOVE)
        unreadable
    }

    /** The manifest on the disk, or null when there is none or it is not one of this module. */
    fun manifest(): Manifest? = storing { onDisk() }

    /** The published copy of [archiveName]. One whose archive is gone or has another size is none. */
    fun current(archiveName: String): PublishedCopy? =
        manifest()?.models?.firstOrNull { it.archiveName == archiveName }?.takeIf { holds(it.sha256, it.sizeBytes) }

    /** True when the archive of [sha256] is there with [size] bytes. The phone checks the digest of what it gets. */
    fun holds(sha256: String, size: Long): Boolean = storing { sizeOf(sha256) == size }

    fun stagingFile(archiveName: String): Path = staging.resolve("$archiveName.part")

    fun archiveFile(sha256: String): Path = archives.resolve("$sha256.tar.bz2")

    fun usableSpace(): Long = storing { usable(root) }

    /** Lists [archiveName] as being downloaded now. */
    fun beginFetch(archiveName: String): Unit = storing {
        running[archiveName] = now()
        write(models())
    }

    /** Ends a download that failed: its part file goes, and its name leaves the manifest. */
    fun abandonFetch(archiveName: String): Unit = storing {
        running.remove(archiveName)
        try {
            Files.deleteIfExists(stagingFile(archiveName))
        } finally {
            write(models())
        }
    }

    /**
     * Moves the checked [part] into place and publishes it as [copy], with the copy it replaces as the previous one,
     * or the one before that when the replaced archive is damaged. An archive that only the old manifest names is
     * deleted after the new one is on the disk. [part] can be the archive itself, when the volume still held it.
     */
    fun publish(part: Path, copy: PublishedCopy): Unit = storing {
        val archive = archiveFile(copy.sha256)
        val isNew = sizeOf(copy.sha256) == null
        val before = models()
        val old = before.firstOrNull { it.archiveName == copy.archiveName }
        val previous = previousOf(old, copy.sha256)
        val after = before - setOfNotNull(old) + copy.copy(previousSha256 = previous, fetchedAt = now())
        try {
            force(part, WRITE)
            Files.move(part, archive, ATOMIC_MOVE)
            force(archives, READ)
            running.remove(copy.archiveName)
            write(after)
        } catch (failure: Throwable) {
            // Asked from the disk: the rename may have come through before the failure.
            if (isNew && copy.sha256 !in named(models())) Files.deleteIfExists(archive)
            throw failure
        }
        deleteReplaced(before, after)
    }

    /**
     * Upstream went back to the previous copy of [archiveName], whose sha256 is [sha256]: the two change places.
     * Nothing is downloaded and nothing is deleted. The manifest holds no size of a previous copy, so the file gives it.
     */
    fun swapBack(archiveName: String, sha256: String, asset: UpstreamAsset, digestSource: DigestSource): Unit = storing {
        val before = models()
        val old = before.firstOrNull { it.archiveName == archiveName && it.previousSha256 == sha256 }
            ?: throw IOException("no previous copy")
        val back = old.copy(
            sha256 = sha256,
            sizeBytes = Files.size(archiveFile(sha256)),
            previousSha256 = old.sha256,
            digestSource = digestSource,
            upstreamAssetId = asset.id,
            upstreamUpdatedAt = asset.updatedAt,
            fetchedAt = now(),
        )
        write(before - old + back)
    }

    private fun previousOf(old: PublishedCopy?, published: String): String? {
        if (old == null) return null
        if (old.sha256 != published && sizeOf(old.sha256) == old.sizeBytes) return old.sha256
        return old.previousSha256?.takeIf { it != published && sizeOf(it) != null }
    }

    // An archive whose size cannot be read is not lost.
    private fun isLost(copy: PublishedCopy): Boolean =
        try {
            sizeOf(copy.sha256) != copy.sizeBytes
        } catch (_: IOException) {
            false
        }

    // Null only when the file is not there. Any other failure is thrown: it says nothing about the file.
    private fun sizeOf(sha256: String): Long? =
        try {
            Files.size(archiveFile(sha256))
        } catch (_: NoSuchFileException) {
            null
        }

    private fun now(): String = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()

    private fun models(): List<PublishedCopy> = onDisk()?.models.orEmpty()

    private fun onDisk(): Manifest? =
        if (Files.exists(manifestFile)) ManifestReader.read(Files.readAllBytes(manifestFile)) else null

    private fun write(models: List<PublishedCopy>) {
        val fetching = running.map { (name, startedAt) -> FetchingItem(name, startedAt) }
        val next = root.resolve("manifest.json.tmp")
        FileChannel.open(next, CREATE, TRUNCATE_EXISTING, WRITE).use { file ->
            val bytes = ByteBuffer.wrap(ManifestWriter.bytes(Manifest(now(), models, fetching)))
            while (bytes.hasRemaining()) file.write(bytes)
            file.force(true)
        }
        Files.move(next, manifestFile, ATOMIC_MOVE)
        force(root, READ)
    }

    // An archive that no manifest names stays: it can be the last copy of a model whose manifest was lost.
    private fun deleteReplaced(before: List<PublishedCopy>, after: List<PublishedCopy>) {
        for (sha256 in named(before) - named(after)) {
            try {
                Files.deleteIfExists(archiveFile(sha256))
            } catch (_: IOException) {
                // The new copy is published by now, so the run goes on.
            }
        }
    }

    private fun named(models: List<PublishedCopy>): Set<String> =
        models.flatMap { listOfNotNull(it.sha256, it.previousSha256) }.toSet()

    private fun force(path: Path, how: OpenOption) = FileChannel.open(path, how).use { it.force(true) }

    private inline fun <T> storing(action: () -> T): T =
        try {
            action()
        } catch (_: IOException) {
            throw MirrorFailure(MirrorReason.STORE_FAILED)
        }
}
