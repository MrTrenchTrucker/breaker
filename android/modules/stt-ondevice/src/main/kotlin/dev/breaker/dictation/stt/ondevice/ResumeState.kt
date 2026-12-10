package dev.breaker.dictation.stt.ondevice

import java.io.File

/**
 * The resume record of one partial download: the sidecar `<id>.download.meta` next to the partial
 * `<id>.download` in the staging directory.
 *
 * The sidecar is plain text, one `key=value` per line: `validator` (the reply's strong ETag, else
 * its Last-Modified) and `total` (the full size in bytes). It is written only when the first reply
 * carries a validator and a known length, before any body byte. Nothing here throws: a sidecar that
 * cannot be read or does not parse is treated as absent, so the download starts from zero.
 *
 * The sidecar only says where to ask from. It never vouches for the bytes: the installer checks the
 * whole file against its SHA-256 and byte-size pin before anything is unpacked.
 */
internal class ResumeMeta(val validator: String, val totalBytes: Long)

/** A partial the next fetch may continue: [haveBytes] already on disk, of [meta]'s total. */
internal class ResumePlan(val haveBytes: Long, val meta: ResumeMeta)

/** A parsed `Content-Range: bytes <first>-<last>/<total>`. */
internal class ContentRange(val first: Long, val last: Long, val total: Long)

/** Suffix of the resume sidecar, added after the partial's own name. */
internal const val META_SUFFIX: String = ".meta"

/** Longest sidecar read; anything larger is not one of ours. */
private const val META_MAX_BYTES = 4096L

/** The sidecar of [partial]. */
internal fun resumeMetaOf(partial: File): File = File(partial.parentFile, partial.name + META_SUFFIX)

internal object ResumeState {

    /** Read the sidecar of [partial]; null when it is absent, too large, unreadable or malformed. */
    fun read(partial: File): ResumeMeta? {
        val meta = resumeMetaOf(partial)
        val text = try {
            if (!meta.isFile || meta.length() > META_MAX_BYTES) return null
            meta.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            return null
        }
        val fields = HashMap<String, String>()
        for (line in text.lines()) {
            if (line.isEmpty()) continue
            val cut = line.indexOf('=')
            if (cut <= 0) return null
            fields[line.substring(0, cut)] = line.substring(cut + 1)
        }
        val validator = fields["validator"]
        val total = fields["total"]?.toLongOrNull()
        if (validator == null || !isUsableValidator(validator) || total == null || total <= 0L) return null
        return ResumeMeta(validator, total)
    }

    /** Write the sidecar of [partial]; false (and no sidecar left) when it cannot be written. */
    fun write(partial: File, meta: ResumeMeta): Boolean {
        val file = resumeMetaOf(partial)
        return try {
            file.writeText("validator=${meta.validator}\ntotal=${meta.totalBytes}\n", Charsets.UTF_8)
            true
        } catch (e: Exception) {
            deleteQuietly(file)
            false
        }
    }

    /**
     * The plan for [partial]: present only when its sidecar parses, the partial holds more than
     * nothing and less than the whole, and (when [pinnedBytes] is above zero) the sidecar's total is
     * the pinned size. Null means start from zero.
     */
    fun plan(partial: File, pinnedBytes: Long): ResumePlan? {
        val meta = read(partial) ?: return null
        val have = try {
            if (!partial.isFile) return null
            partial.length()
        } catch (e: Exception) {
            return null
        }
        if (have <= 0L || have >= meta.totalBytes) return null
        if (pinnedBytes > 0L && meta.totalBytes != pinnedBytes) return null
        return ResumePlan(have, meta)
    }

    /** Delete [partial] and its sidecar; never throws. */
    fun discard(partial: File) {
        deleteQuietly(partial)
        deleteQuietly(resumeMetaOf(partial))
    }

    /** Delete the sidecar of [partial] only; never throws. */
    fun dropMeta(partial: File) {
        deleteQuietly(resumeMetaOf(partial))
    }

    /**
     * The validator If-Range may carry for [reply]: a strong ETag, else Last-Modified, else null.
     * A weak ETag is never used: If-Range must not carry one.
     */
    fun validatorOf(reply: HttpReply): String? {
        val etag = reply.etag?.trim()
        if (etag != null && !etag.startsWith("W/") && isUsableValidator(etag)) return etag
        val date = reply.lastModified?.trim()
        if (date != null && isUsableValidator(date)) return date
        return null
    }

    /** Parse `bytes <first>-<last>/<total>`; null for anything else, a `*` included. */
    fun parseContentRange(value: String?): ContentRange? {
        val text = value?.trim() ?: return null
        if (!text.startsWith("bytes ")) return null
        val spec = text.removePrefix("bytes ").trim()
        val slash = spec.indexOf('/')
        val dash = spec.indexOf('-')
        if (slash < 0 || dash < 0 || dash > slash) return null
        val first = spec.substring(0, dash).toLongOrNull() ?: return null
        val last = spec.substring(dash + 1, slash).toLongOrNull() ?: return null
        val total = spec.substring(slash + 1).toLongOrNull() ?: return null
        if (first < 0L || last < first || total <= last) return null
        return ContentRange(first, last, total)
    }

    /** True when [reply] continues [plan] to the end: start, end and total all agree, and the pin too. */
    fun continues(reply: HttpReply, plan: ResumePlan, pinnedBytes: Long): Boolean {
        val range = parseContentRange(reply.contentRange) ?: return false
        if (range.first != plan.haveBytes) return false
        if (range.total != plan.meta.totalBytes || range.last != range.total - 1L) return false
        if (pinnedBytes > 0L && range.total != pinnedBytes) return false
        val declared = reply.contentLength
        return declared < 0L || declared == range.total - range.first
    }

    private fun isUsableValidator(value: String): Boolean =
        value.isNotBlank() && value.length <= 1024 && value.none { it == '\n' || it == '\r' || it.code < 0x20 }

    private fun deleteQuietly(file: File) {
        try {
            file.delete()
        } catch (e: Exception) {
            // Nothing more can be done here; a leftover is swept at the next install.
        }
    }
}
