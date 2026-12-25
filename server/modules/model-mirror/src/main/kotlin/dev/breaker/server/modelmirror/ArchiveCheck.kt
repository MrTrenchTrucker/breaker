package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelFiles
import dev.breaker.shared.models.ModelLimits
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * The longest entry name in characters, a leading "./" and a folder's closing slash included. The
 * registry holds no such limit; the phone's unpack (stt-ondevice) uses the same number.
 */
internal const val MAX_PATH_LENGTH = 128

/** The rule of the read-through an archive broke. A run reports every one of them as UNPACK_REFUSED. */
internal enum class ArchiveBreach {
    NO_RULES,
    TOO_MANY_ENTRIES,
    ABSOLUTE_PATH,
    PARENT_SEGMENT,
    BAD_NAME,
    PATH_TOO_LONG,
    TOO_DEEP,
    NOT_REGULAR,
    ENTRY_TOO_LARGE,
    DAMAGED_HEADER,
    OUTSIDE_TOP,
    REPEATED_NAME,
    STREAM_TOO_LARGE,
    NO_END_MARKER,
    TRAILING_DATA,
    MISSING_FILE,
    EMPTY_FILE,
    WRITTEN_TOO_LARGE,
    UNREADABLE,
}

/**
 * Steps 8 and 9 of one run (this module's AGENTS.md, section 3): the size, then the sha256, then a
 * read-through of the bzip2 tar by the rules of the phone's unpack, so a published archive is one the
 * phone can unpack. The archive is only read; nothing is written.
 *
 * @param openArchive opens the archive for reading; replaceable for tests.
 */
internal class ArchiveCheck(private val openArchive: (Path) -> InputStream = { Files.newInputStream(it) }) {

    /**
     * Returns when [file] may be published.
     *
     * @throws MirrorFailure when it may not.
     */
    fun check(file: Path, expectedSize: Long, expectedSha256: String, entry: ModelEntry) {
        try {
            if (Files.size(file) != expectedSize) throw MirrorFailure(MirrorReason.SIZE_MISMATCH)
            if (sha256Of(file) != expectedSha256) throw MirrorFailure(MirrorReason.DIGEST_MISMATCH)
        } catch (_: IOException) {
            // The volume could not be read, so nothing is known about the bytes.
            throw MirrorFailure(MirrorReason.STORE_FAILED)
        }
        if (firstBreach(file, entry) != null) throw MirrorFailure(MirrorReason.UNPACK_REFUSED)
    }

    /** The first rule [file] breaks, or null when it breaks none. Only the tests ask for the rule itself. */
    internal fun firstBreach(file: Path, entry: ModelEntry): ArchiveBreach? {
        val files = entry.files ?: return ArchiveBreach.NO_RULES
        val limits = entry.limits ?: return ArchiveBreach.NO_RULES
        return try {
            openArchive(file).use { raw ->
                val compressed = BufferedInputStream(raw, BUFFER_BYTES)
                // false: only the first bzip2 stream is read, as on the phone; a second one is left over.
                val tar = TarBytes(BZip2CompressorInputStream(compressed, false), limits.maxStreamBytes)
                readThrough(tar, files, limits)
                    ?: if (compressed.read() >= 0) ArchiveBreach.TRAILING_DATA else null
            }
        } catch (_: StreamTooLarge) {
            ArchiveBreach.STREAM_TOO_LARGE
        } catch (_: IOException) {
            ArchiveBreach.UNREADABLE
        } catch (_: RuntimeException) {
            // The library answers some damaged headers and blocks with one of these.
            ArchiveBreach.UNREADABLE
        }
    }

    private fun sha256Of(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        openArchive(file).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val got = input.read(buffer)
                if (got < 0) break
                digest.update(buffer, 0, got)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun readThrough(bytes: TarBytes, files: ModelFiles, limits: ModelLimits): ArchiveBreach? {
        val tar = TarArchiveInputStream(bytes)
        val wanted = listOf(files.encoder, files.decoder, files.joiner, files.tokens)
        val sizes = HashMap<String, Long>()
        val seen = HashSet<String>()
        var top: String? = null
        var entries = 0
        var lastEntryEnd = 0L
        while (true) {
            val item = tar.nextEntry ?: break
            entries++
            if (entries > limits.maxEntries) return ArchiveBreach.TOO_MANY_ENTRIES
            val breach = nameBreach(item, limits) ?: kindBreach(item, limits)
            if (breach != null) return breach
            val segments = bareName(item).split('/')
            if (!item.isDirectory && segments.size < 2) return ArchiveBreach.OUTSIDE_TOP
            val first = top ?: segments[0].also { top = it }
            if (segments[0] != first) return ArchiveBreach.OUTSIDE_TOP
            // Lower-cased, as the phone compares them.
            if (!seen.add(segments.joinToString("/").lowercase())) return ArchiveBreach.REPEATED_NAME
            if (!item.isDirectory && segments.size == 2 && segments[1] in wanted) sizes[segments[1]] = item.size
            // The reader stands at the first byte of the content; content is padded to whole blocks.
            lastEntryEnd = bytes.count + (item.size + TAR_BLOCK - 1) / TAR_BLOCK * TAR_BLOCK
        }
        bytes.readToEnd()
        return endBreach(bytes, lastEntryEnd) ?: filesBreach(wanted, sizes, limits)
    }

    /**
     * The library ends quietly on a tar without its end marker and reads past bytes behind it, so both
     * are worked out from the positions: after the last entry come two zero blocks or more, and nothing else.
     */
    private fun endBreach(bytes: TarBytes, lastEntryEnd: Long): ArchiveBreach? = when {
        bytes.dataEnd > lastEntryEnd -> ArchiveBreach.TRAILING_DATA
        bytes.count - lastEntryEnd < 2 * TAR_BLOCK -> ArchiveBreach.NO_END_MARKER
        else -> null
    }

    private fun filesBreach(wanted: List<String>, sizes: Map<String, Long>, limits: ModelLimits): ArchiveBreach? = when {
        wanted.any { it !in sizes } -> ArchiveBreach.MISSING_FILE
        sizes.values.any { it < 1L } -> ArchiveBreach.EMPTY_FILE
        sizes.values.sum() > limits.maxWrittenBytes -> ArchiveBreach.WRITTEN_TOO_LARGE
        else -> null
    }

    private fun nameBreach(item: TarArchiveEntry, limits: ModelLimits): ArchiveBreach? {
        val bare = bareName(item)
        val segments = bare.split('/')
        return when {
            item.name.startsWith("/") -> ArchiveBreach.ABSOLUTE_PATH
            ".." in segments -> ArchiveBreach.PARENT_SEGMENT
            bare.any { it == '\\' || it !in ' '..'~' } -> ArchiveBreach.BAD_NAME
            segments.any { it.isEmpty() || it == "." } -> ArchiveBreach.BAD_NAME
            item.name.length > MAX_PATH_LENGTH -> ArchiveBreach.PATH_TOO_LONG
            segments.size > limits.maxDepth -> ArchiveBreach.TOO_DEEP
            else -> null
        }
    }

    private fun kindBreach(item: TarArchiveEntry, limits: ModelLimits): ArchiveBreach? = when {
        item.linkFlag !in PLAIN_KINDS -> ArchiveBreach.NOT_REGULAR
        item.isDirectory && item.size != 0L -> ArchiveBreach.NOT_REGULAR
        item.isSparse -> ArchiveBreach.NOT_REGULAR
        item.size !in 0L..limits.maxEntryBytes -> ArchiveBreach.ENTRY_TOO_LARGE
        !item.isCheckSumOK -> ArchiveBreach.DAMAGED_HEADER
        else -> null
    }

    /** The name without one leading "./" and without a folder's closing slash. */
    private fun bareName(item: TarArchiveEntry): String {
        val name = item.name.removePrefix("./")
        return if (item.isDirectory) name.removeSuffix("/") else name
    }

    private class StreamTooLarge : IOException()

    /**
     * The decompressed tar. It counts every byte, the skipped ones too, stops past [limit], and
     * remembers where the last byte that is not zero ended.
     */
    private class TarBytes(private val source: InputStream, private val limit: Long) : InputStream() {
        var count = 0L
            private set
        var dataEnd = 0L
            private set

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        // skip() of InputStream reads through this function, so a skipped byte is counted as well.
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val got = source.read(buffer, offset, length)
            if (got <= 0) return got
            val last = (offset + got - 1 downTo offset).firstOrNull { buffer[it] != ZERO }
            if (last != null) dataEnd = count + (last - offset) + 1
            count += got
            if (count > limit) throw StreamTooLarge()
            return got
        }

        fun readToEnd() {
            val buffer = ByteArray(BUFFER_BYTES)
            while (read(buffer, 0, buffer.size) >= 0) { /* the limit and the bzip2 end check apply */ }
        }
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val TAR_BLOCK = 512L
        const val ZERO: Byte = 0

        /** Tar kinds that are a plain file (NUL in the oldest format, '0') or a folder ('5'). */
        val PLAIN_KINDS: Set<Byte> = setOf(0, 48, 53)
    }
}
