package dev.breaker.server.training.model

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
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
 * - bzip2 around a tar, read to the very end; at most 32 MiB decompressed;
 * - at most 32 entries; only regular files and folders, no link of any kind;
 * - every name relative, no "." / ".." / empty segment, at most 128 characters, at most 4 deep;
 * - every entry at most 16 MiB;
 * - the four model files each exactly one folder deep (`<folder>/<name>`) with content, and
 *   together at most 8 MiB;
 * - tokens.txt holds every token of the fixed wake and send phrases.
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

    /** The word marker of the phone's tokeniser, U+2581. */
    private const val MARK = "▁"

    /** Every token of FixedPhrases (wake, send, send without the apostrophe). */
    val PHRASE_TOKENS: Set<String> = setOf(
        "${MARK}B", "RE", "A", "K", "ER", "${MARK}AND", "${MARK}I", "'", "M", "${MARK}GO", "NE",
    )

    /** Why an archive was refused; null from [check] means it passed. */
    enum class Refusal {
        NOT_READABLE, TOO_MANY_ENTRIES, STREAM_TOO_LARGE, ENTRY_TOO_LARGE, BAD_NAME, LINK_OR_SPECIAL,
        MISSING_FILE, WRITTEN_TOO_LARGE, TOKENS_MISSING,
    }

    fun check(archive: ByteArray): Refusal? {
        val found = HashMap<String, Long>()
        var tokensText: String? = null
        var entries = 0
        try {
            val bounded = BoundedStream(BZip2CompressorInputStream(ByteArrayInputStream(archive), false), MAX_STREAM_BYTES)
            TarArchiveInputStream(bounded).use { tar ->
                while (true) {
                    val entry: TarArchiveEntry = tar.nextEntry ?: break
                    entries += 1
                    if (entries > MAX_ENTRIES) return Refusal.TOO_MANY_ENTRIES
                    if (!entry.isFile && !entry.isDirectory) return Refusal.LINK_OR_SPECIAL
                    if (entry.isSymbolicLink || entry.isLink) return Refusal.LINK_OR_SPECIAL
                    if (entry.size > MAX_ENTRY_BYTES || entry.size < 0) return Refusal.ENTRY_TOO_LARGE
                    val name = entry.name.trimEnd('/')
                    if (!goodName(name)) return Refusal.BAD_NAME
                    val segments = name.split('/')
                    if (!entry.isDirectory && segments.size == 2 && segments[1] in MODEL_FILES) {
                        if (segments[1] in found) return Refusal.BAD_NAME
                        val bytes = tar.readNBytes(MAX_ENTRY_BYTES.toInt() + 1)
                        found[segments[1]] = bytes.size.toLong()
                        if (segments[1] == TOKENS) tokensText = String(bytes, Charsets.UTF_8)
                    }
                }
                // Read to the end, so a missing trailer or bytes after it are noticed.
                while (bounded.read() != -1) {
                    // drain
                }
            }
        } catch (_: StreamTooLarge) {
            return Refusal.STREAM_TOO_LARGE
        } catch (_: IOException) {
            return Refusal.NOT_READABLE
        } catch (_: IllegalArgumentException) {
            return Refusal.NOT_READABLE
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

    private fun goodName(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("/") || name.contains('\\')) return false
        if (name.length > MAX_PATH_LENGTH) return false
        val segments = name.split('/')
        if (segments.size > MAX_DEPTH) return false
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }

    private class StreamTooLarge : IOException("stream too large")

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

        private fun add(n: Long) {
            count += n
            if (count > limit) throw StreamTooLarge()
        }
    }
}
