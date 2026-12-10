package dev.breaker.server.training.model

import dev.breaker.server.training.Fixtures
import java.io.ByteArrayOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the cases in archive_parity_cases.json through [ArchiveCheck]. Each case says whether the
 * phone refuses the archive ("refused_by_phone"), the phone's own ExtractionReason name for the
 * refusal ("phone_reason"), and the reason the server must give ("expected_reason", null when the
 * archive passes). Each case outside [PLAN_LIST_CASES] also has a "why" line naming the phone rule.
 *
 * Spec keys (all optional except "entries"):
 *  - entries: a list of {"path", "type": file | dir | symlink | hardlink | other, "content" (text;
 *    "@phrase_tokens" means the fixed phrase token table), "size_bytes" (zero bytes of this size in
 *    place of content), "link" (target of a symlink or hardlink), "typeflag" (one character, for
 *    "other"), "path_pad" (that many "a" characters appended to the path), "path_suffix" (text
 *    appended after that, for a folder's trailing slash)};
 *  - extra_files: that many one-byte files "user-kws/extra<n>", written after the entries;
 *  - corrupt_checksum: the first header's checksum is made wrong;
 *  - trailing: "junk_bytes" or "second_stream", written after the compressed stream;
 *  - truncate_bytes: that many bytes cut off the end of the compressed stream;
 *  - raw: the whole input is this text, not an archive.
 *
 * The archives are written by hand as ustar headers, so every type flag and checksum is exact.
 */
class ArchiveParityTest {

    @Test
    fun the_server_gives_the_phones_verdict_and_reason_for_every_case() {
        for (case in cases()) {
            val observed = ArchiveCheck.check(build(case.spec))
            if (case.refusedByPhone) {
                assertEquals("${case.name}: observed ${observed}", case.expectedReason, observed?.name)
            } else {
                assertNull("${case.name}: observed ${observed}", observed)
            }
        }
    }

    @Test
    fun the_cases_cover_every_phone_refusal_in_the_list() {
        val covered = cases().mapNotNull { it.phoneReason }.toSet()
        assertTrue("phone refusals with no case: ${REQUIRED_PHONE_REASONS - covered}", covered.containsAll(REQUIRED_PHONE_REASONS))
    }

    @Test
    fun a_case_names_a_phone_reason_and_an_expected_reason_exactly_when_the_phone_refuses() {
        for (case in cases()) {
            assertEquals(case.name, case.refusedByPhone, case.phoneReason != null)
            assertEquals(case.name, case.refusedByPhone, case.expectedReason != null)
            assertEquals(case.name, case.phoneReason, case.expectedReason)
        }
    }

    @Test
    fun every_case_outside_the_plan_list_says_why() {
        val all = cases()
        val names = all.map { it.name }.toSet()
        assertTrue("plan-list cases missing from the file: ${PLAN_LIST_CASES - names}", names.containsAll(PLAN_LIST_CASES))
        val missing = all.filter { it.name !in PLAN_LIST_CASES }.filter { it.why.isNullOrBlank() }.map { it.name }
        assertTrue("cases outside the plan list with no why: $missing", missing.isEmpty())
    }

    private fun cases(): List<ParityCase> {
        val stream = requireNotNull(ArchiveParityTest::class.java.getResourceAsStream(CASES_RESOURCE)) {
            "missing test resource $CASES_RESOURCE"
        }
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return (MiniJson(text).value() as List<*>).map { item ->
            val m = item as Map<*, *>
            ParityCase(
                name = m["name"] as String,
                why = m["why"] as String?,
                refusedByPhone = m["refused_by_phone"] as Boolean,
                phoneReason = m["phone_reason"] as String?,
                expectedReason = m["expected_reason"] as String?,
                spec = m["spec"] as Map<*, *>,
            )
        }
    }
}

private const val CASES_RESOURCE = "/archive_parity_cases.json"
private const val TAR_BLOCK = 512
private const val NAME_FIELD = 100

/** The phone's archive-level refusal names (ExtractionReason), each one needs at least one case. */
private val REQUIRED_PHONE_REASONS: Set<String> = setOf(
    "ABSOLUTE_PATH",
    "PARENT_SEGMENT",
    "BAD_NAME",
    "PATH_TOO_LONG",
    "TOO_DEEP",
    "SYMLINK",
    "HARDLINK",
    "NOT_REGULAR",
    "TOO_MANY_ENTRIES",
    "ENTRY_TOO_LARGE",
    "WRITTEN_TOO_LARGE",
    "STREAM_TOO_LARGE",
    "STREAM_ERROR",
    "TRUNCATED",
    "DUPLICATE_NAME",
    "OUTSIDE_TOP",
    "MISSING_FILE",
)

/**
 * The cases the plan named itself: the passing archive, the two near-misses, and the plan's own
 * refusals (folder listed twice counts under the plan's DUPLICATE_NAME rule, which covers every
 * entry). Every other case must say why in its "why" key.
 */
private val PLAN_LIST_CASES: Set<String> = setOf(
    "phone layout passes",
    "extra files in the same top folder pass",
    "names that differ by more than case pass",
    "file directly in the archive root is refused",
    "second top folder is refused",
    "same name in another case is refused",
    "folder listed twice is refused",
    "damaged header checksum is refused",
    "junk bytes after the compressed stream are refused",
    "second compressed stream is refused",
)

private class ParityCase(
    val name: String,
    val why: String?,
    val refusedByPhone: Boolean,
    val phoneReason: String?,
    val expectedReason: String?,
    val spec: Map<*, *>,
)

/** The archive a case describes, as bytes. */
private fun build(spec: Map<*, *>): ByteArray {
    (spec["raw"] as String?)?.let { return it.toByteArray(Charsets.UTF_8) }
    val tar = ByteArrayOutputStream()
    val corruptFirst = spec["corrupt_checksum"] == true
    val entries = (spec["entries"] as List<*>).map { it as Map<*, *> }
    entries.forEachIndexed { index, entry -> writeEntry(tar, entry, corrupt = corruptFirst && index == 0) }
    repeat((spec["extra_files"] as Long?)?.toInt() ?: 0) { n ->
        writeEntry(tar, mapOf("path" to "user-kws/extra$n", "type" to "file", "content" to "x"), corrupt = false)
    }
    tar.write(ByteArray(2 * TAR_BLOCK))
    val out = ByteArrayOutputStream()
    out.write(bzip2(tar.toByteArray()))
    when (spec["trailing"] as String?) {
        "junk_bytes" -> out.write("junk".toByteArray(Charsets.US_ASCII))
        "second_stream" -> out.write(bzip2("second".toByteArray(Charsets.US_ASCII)))
    }
    val bytes = out.toByteArray()
    val cut = (spec["truncate_bytes"] as Long?)?.toInt() ?: 0
    return bytes.copyOf(bytes.size - cut)
}

private fun writeEntry(tar: ByteArrayOutputStream, entry: Map<*, *>, corrupt: Boolean) {
    val path = (entry["path"] as String) + "a".repeat((entry["path_pad"] as Long?)?.toInt() ?: 0) +
        ((entry["path_suffix"] as String?) ?: "")
    val type = entry["type"] as String
    val flag: Char = when (type) {
        "file" -> '0'
        "dir" -> '5'
        "symlink" -> '2'
        "hardlink" -> '1'
        "other" -> (entry["typeflag"] as String).single()
        else -> error("unknown entry type $type")
    }
    val content = entry["content"] as String?
    val data: ByteArray = when {
        entry["size_bytes"] != null -> ByteArray((entry["size_bytes"] as Long).toInt())
        content == "@phrase_tokens" -> Fixtures.tokensText().toByteArray(Charsets.UTF_8)
        else -> (content ?: "").toByteArray(Charsets.UTF_8)
    }
    val link = (entry["link"] as String?) ?: ""
    val pathBytes = path.toByteArray(Charsets.UTF_8)
    if (pathBytes.size > NAME_FIELD) {
        // A GNU long-name record carries the full name when it is longer than the header field.
        writeHeader(tar, "././@LongLink", "", 'L', pathBytes + byteArrayOf(0), corrupt = false)
    }
    writeHeader(tar, path, link, flag, data, corrupt)
}

private fun writeHeader(
    tar: ByteArrayOutputStream,
    name: String,
    link: String,
    flag: Char,
    data: ByteArray,
    corrupt: Boolean,
) {
    val h = ByteArray(TAR_BLOCK)
    fun put(at: Int, text: String, width: Int) {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        bytes.copyInto(h, at, 0, minOf(bytes.size, width))
    }
    put(0, name, NAME_FIELD)
    put(100, "0000644", 7)
    put(108, "0000000", 7)
    put(116, "0000000", 7)
    put(124, data.size.toString(8).padStart(11, '0'), 11)
    put(136, "00000000000", 11)
    h[156] = flag.code.toByte()
    put(157, link, NAME_FIELD)
    put(257, "ustar", 5)
    put(263, "00", 2)
    for (i in 148 until 156) h[i] = ' '.code.toByte()
    var sum = 0
    for (b in h) sum += b.toInt() and 0xff
    if (corrupt) sum += 1
    put(148, sum.toString(8).padStart(6, '0'), 6)
    h[154] = 0
    h[155] = ' '.code.toByte()
    tar.write(h)
    if (data.isNotEmpty()) {
        tar.write(data)
        tar.write(ByteArray((TAR_BLOCK - data.size % TAR_BLOCK) % TAR_BLOCK))
    }
}

private fun bzip2(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    BZip2CompressorOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
}

/**
 * A small JSON reader for the cases file: objects, arrays, strings, integers, true, false and null.
 * The training module has no JSON library on its test classpath, and the build file is not changed here.
 */
private class MiniJson(private val s: String) {
    private var at = 0

    fun value(): Any? {
        skipSpace()
        return when (s[at]) {
            '{' -> obj()
            '[' -> list()
            '"' -> text()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> number()
        }
    }

    private fun obj(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        at++
        skipSpace()
        if (s[at] == '}') {
            at++
            return out
        }
        do {
            skipSpace()
            val key = text()
            skipSpace()
            expect(':')
            out[key] = value()
            skipSpace()
            val c = s[at++]
        } while (c == ',')
        if (s[at - 1] != '}') fail("object")
        return out
    }

    private fun list(): List<Any?> {
        val out = ArrayList<Any?>()
        at++
        skipSpace()
        if (s[at] == ']') {
            at++
            return out
        }
        do {
            out.add(value())
            skipSpace()
            val c = s[at++]
        } while (c == ',')
        if (s[at - 1] != ']') fail("array")
        return out
    }

    private fun text(): String {
        expect('"')
        val out = StringBuilder()
        var c = s[at++]
        while (c != '"') {
            if (c == '\\') {
                when (val e = s[at++]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'u' -> {
                        out.append(s.substring(at, at + 4).toInt(16).toChar())
                        at += 4
                    }
                    else -> out.append(e)
                }
            } else {
                out.append(c)
            }
            c = s[at++]
        }
        return out.toString()
    }

    private fun <T> word(w: String, v: T): T {
        if (!s.startsWith(w, at)) fail(w)
        at += w.length
        return v
    }

    private fun number(): Long {
        val start = at
        if (s[at] == '-') at++
        while (at < s.length && s[at].isDigit()) at++
        if (at == start) fail("value")
        return s.substring(start, at).toLong()
    }

    private fun expect(c: Char) {
        skipSpace()
        if (s[at] != c) fail("'$c'")
        at++
    }

    private fun skipSpace() {
        while (at < s.length && s[at].isWhitespace()) at++
    }

    private fun fail(what: String): Nothing = throw IllegalArgumentException("bad JSON ($what) at $at")
}
