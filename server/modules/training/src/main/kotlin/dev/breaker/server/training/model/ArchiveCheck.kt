package dev.breaker.server.training.model

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * Checks a trainer's archive against what the phone will accept as a user keyword model, so a
 * model the phone would refuse is never published (it ends the job as training_error instead).
 *
 * The rules mirror the phone's keyword extraction profile and entry rules
 * (android/modules/stt-ondevice: ExtractionProfiles KEYWORD, EntryRules, ModelExtractor,
 * UserKeywordCheck, FixedPhrases). This module cannot import them, so they are written out here;
 * a change on the phone side has to be made here too. The phone checks again in any case: this
 * is the server refusing to publish, not a replacement for the phone's own checks (T21).
 *
 * Every refusal is named as the phone names it (ExtractionReason in
 * android/modules/stt-ondevice ExtractionOutcome.kt), so a log line or a test reads the same on
 * both sides. The phone has no name of its own for a damaged header, bytes after the stream, a
 * file outside the top folder or a second top folder: those are STREAM_ERROR and OUTSIDE_TOP.
 *
 * - bzip2 around a tar, read to the very end, and nothing after the compressed stream
 *   (STREAM_ERROR); at most 32 MiB decompressed, skipped entries included (STREAM_TOO_LARGE); a
 *   read failure is TRUNCATED when an end-of-file error is raised or when the input runs out before
 *   the compressed stream ends, and STREAM_ERROR otherwise;
 * - at most 32 entries (TOO_MANY_ENTRIES); only plain files and folders: a symbolic link is SYMLINK,
 *   a hard link is HARDLINK, and any other type, a folder that declares data, a negative size or a
 *   sparse entry is NOT_REGULAR; a header whose checksum is wrong is STREAM_ERROR;
 * - names: a leading "/" is ABSOLUTE_PATH, a ".." segment is PARENT_SEGMENT, a character outside
 *   printable ASCII, a backslash, or an empty or "." segment is BAD_NAME, more than 128 characters
 *   (the name as the header gives it, a leading "./" and a folder's trailing slash included) is
 *   PATH_TOO_LONG, more than 4 segments is TOO_DEEP; one leading "./" is accepted;
 * - every entry at most 16 MiB (ENTRY_TOO_LARGE);
 * - every entry inside the first entry's top folder, and no file directly in the archive root
 *   (OUTSIDE_TOP);
 * - no two entries with the same name, compared lower-cased over the full path, folders included
 *   (DUPLICATE_NAME);
 * - the four model files each exactly one folder deep (`<folder>/<name>`) with content, and
 *   together at most 8 MiB (MISSING_FILE, WRITTEN_TOO_LARGE);
 * - tokens.txt holds every token of the fixed wake and send phrases (TOKENS_MISSING, the phone's
 *   UserKeywordReason name; the token table is checked there, not by the extractor).
 */
internal object ArchiveCheck {
    const val ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
    const val JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val TOKENS = "tokens.txt"
    val MODEL_FILES: List<String> = listOf(ENCODER, DECODER, JOINER, TOKENS)

    private const val MIB = 1_048_576L
    private const val MAX_ENTRIES = 32
    private const val MAX_ENTRY_BYTES = 16 * MIB
    private const val MAX_WRITTEN_BYTES = 8 * MIB
    private const val MAX_STREAM_BYTES = 32 * MIB
    private const val MAX_PATH_LENGTH = 128
    private const val MAX_DEPTH = 4
    private const val MAX_CAUSES = 8

    /** Tar type flags the phone takes as plain: NUL (oldest format), '0' (file), '5' (folder). */
    private const val FLAG_OLD_FILE: Byte = 0
    private const val FLAG_FILE: Byte = 48
    private const val FLAG_FOLDER: Byte = 53

    private const val FIRST_PRINTABLE = 0x20
    private const val LAST_PRINTABLE = 0x7e

    /** The word marker of the phone's tokeniser, U+2581. */
    private const val MARK = "▁"

    /** Every token of FixedPhrases (wake, send, send without the apostrophe). */
    val PHRASE_TOKENS: Set<String> = setOf(
        "${MARK}B", "RE", "A", "K", "ER", "${MARK}AND", "${MARK}I", "'", "M", "${MARK}GO", "NE",
    )

    /**
     * Why an archive was refused; null from [check] means it passed. Each name is the phone's own
     * ExtractionReason name, except TOKENS_MISSING, which is the phone's UserKeywordReason name.
     */
    enum class Refusal {
        ABSOLUTE_PATH, PARENT_SEGMENT, BAD_NAME, PATH_TOO_LONG, TOO_DEEP,
        SYMLINK, HARDLINK, NOT_REGULAR,
        TOO_MANY_ENTRIES, ENTRY_TOO_LARGE, WRITTEN_TOO_LARGE, STREAM_TOO_LARGE,
        STREAM_ERROR, TRUNCATED, DUPLICATE_NAME, OUTSIDE_TOP, MISSING_FILE,
        TOKENS_MISSING,
    }

    fun check(archive: ByteArray): Refusal? {
        val source = ByteArrayInputStream(archive)
        val found = HashMap<String, Long>()
        val seen = HashSet<String>()
        var top: String? = null
        var tokensText: String? = null
        var entries = 0
        var finished = false
        try {
            val bounded = BoundedStream(BZip2CompressorInputStream(source, false), MAX_STREAM_BYTES)
            TarArchiveInputStream(bounded).use { tar ->
                while (true) {
                    val entry: TarArchiveEntry = tar.nextEntry ?: break
                    entries += 1
                    if (entries > MAX_ENTRIES) return Refusal.TOO_MANY_ENTRIES
                    val folder = entry.isDirectory
                    val nameProblem = nameRefusal(entry.name, folder)
                    if (nameProblem != null) return nameProblem
                    if (entry.isSymbolicLink) return Refusal.SYMLINK
                    if (entry.isLink) return Refusal.HARDLINK
                    val flag = entry.linkFlag
                    val plain = flag == FLAG_OLD_FILE || flag == FLAG_FILE || flag == FLAG_FOLDER
                    if (!plain || (flag == FLAG_FOLDER && !folder)) return Refusal.NOT_REGULAR
                    if (folder && entry.size != 0L) return Refusal.NOT_REGULAR
                    if (entry.size < 0L) return Refusal.NOT_REGULAR
                    if (entry.size > MAX_ENTRY_BYTES) return Refusal.ENTRY_TOO_LARGE
                    if (entry.isSparse) return Refusal.NOT_REGULAR
                    if (!entry.isCheckSumOK) return Refusal.STREAM_ERROR
                    val segments = normalised(entry.name, folder).split('/')
                    if (!folder && segments.size < 2) return Refusal.OUTSIDE_TOP
                    val first = top ?: segments[0].also { top = it }
                    if (segments[0] != first) return Refusal.OUTSIDE_TOP
                    if (!seen.add(segments.joinToString("/").lowercase(Locale.ROOT))) return Refusal.DUPLICATE_NAME
                    if (!folder && segments.size == 2 && segments[1] in MODEL_FILES) {
                        val bytes = tar.readNBytes(MAX_ENTRY_BYTES.toInt() + 1)
                        found[segments[1]] = bytes.size.toLong()
                        if (segments[1] == TOKENS) tokensText = String(bytes, Charsets.UTF_8)
                    }
                }
                // Read to the end, so a missing trailer is noticed.
                while (bounded.read() != -1) {
                    // drain
                }
                finished = true
                // Nothing may follow the compressed stream: a second stream or junk bytes.
                if (source.read() != -1) return Refusal.STREAM_ERROR
            }
        } catch (_: StreamTooLarge) {
            return Refusal.STREAM_TOO_LARGE
        } catch (e: IOException) {
            return failureReason(e, source, finished)
        } catch (_: IllegalArgumentException) {
            return Refusal.STREAM_ERROR
        }
        if (MODEL_FILES.any { (found[it] ?: 0L) <= 0L }) return Refusal.MISSING_FILE
        if (found.values.sum() > MAX_WRITTEN_BYTES) return Refusal.WRITTEN_TOO_LARGE
        if (!tokensOf(tokensText.orEmpty()).containsAll(PHRASE_TOKENS)) return Refusal.TOKENS_MISSING
        return null
    }

    /** The phone's token-line rule (KeywordTokenFile): the token, the last space, then digits only. */
    internal fun tokensOf(text: String): Set<String> {
        val tokens = HashSet<String>()
        for (line in text.lines()) {
            val cut = line.lastIndexOf(' ')
            if (cut <= 0) continue
            val number = line.substring(cut + 1)
            if (number.isEmpty() || !number.all { it in '0'..'9' }) continue
            val piece = line.substring(0, cut)
            if (piece.isBlank()) continue
            tokens.add(piece)
        }
        return tokens
    }

    /** The name as the phone compares it: one leading "./" dropped, and one trailing "/" on a folder. */
    private fun normalised(name: String, folder: Boolean): String {
        val bare = name.removePrefix("./")
        return if (folder) bare.removeSuffix("/") else bare
    }

    /** The phone's name rules (EntryRules.checkName), in the phone's order, each with the phone's reason; null when the name passes. */
    private fun nameRefusal(name: String, folder: Boolean): Refusal? {
        if (name.startsWith("/")) return Refusal.ABSOLUTE_PATH
        val trimmed = normalised(name, folder)
        val segments = trimmed.split('/')
        if (segments.any { it == ".." }) return Refusal.PARENT_SEGMENT
        if (trimmed.any { it == '\\' || it.code < FIRST_PRINTABLE || it.code > LAST_PRINTABLE }) return Refusal.BAD_NAME
        if (segments.any { it.isEmpty() || it == "." }) return Refusal.BAD_NAME
        if (name.length > MAX_PATH_LENGTH) return Refusal.PATH_TOO_LONG
        if (segments.size > MAX_DEPTH) return Refusal.TOO_DEEP
        return null
    }

    /**
     * The reason for a read failure that is not the stream bound. It is TRUNCATED when an
     * end-of-file error is among the failure's causes, or when the input ran out before the
     * compressed stream reached its end; otherwise STREAM_ERROR. The rule reads the kind of error
     * and how much input is left, never any error text.
     */
    private fun failureReason(e: Throwable, source: ByteArrayInputStream, finished: Boolean): Refusal {
        var cause: Throwable? = e
        var depth = 0
        while (cause != null && depth++ < MAX_CAUSES) {
            if (cause is StreamTooLarge) return Refusal.STREAM_TOO_LARGE
            if (cause is EOFException) return Refusal.TRUNCATED
            cause = cause.cause
        }
        return if (!finished && source.available() == 0) Refusal.TRUNCATED else Refusal.STREAM_ERROR
    }

    private class StreamTooLarge : IOException("stream too large")

    /** Counts every byte the decompressor produces, skipped entries included, and stops past [limit]. */
    private class BoundedStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int {
            val value = super.read()
            if (value != -1) add(1)
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) add(n.toLong())
            return n
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0) add(skipped)
            return skipped
        }

        private fun add(n: Long) {
            count += n
            if (count > limit) throw StreamTooLarge()
        }
    }
}
