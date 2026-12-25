package dev.breaker.server.modelmirror

import dev.breaker.server.modelmirror.TarFixtures.file
import dev.breaker.server.modelmirror.TarFixtures.folder
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelLimits
import dev.breaker.shared.models.ModelRegistry
import java.io.InputStream
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * One test per rule of the read-through. Each starts from [good], which passes, changes one thing, and
 * asks for the rule by name: a run reports the same reason for all of them, so a refusal by a
 * neighbouring rule would look right. A limit is probed on both sides.
 */
class ArchiveCheckRefusalTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val names = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")
    private val good = listOf(folder("top/")) + names.map { file("top/$it") }
    private val roomy = ModelLimits(
        maxEntryBytes = 100_000L,
        maxWrittenBytes = 100_000L,
        maxStreamBytes = 1_000_000L,
        maxEntries = 32,
        maxDepth = 4,
    )

    private fun entry(limits: ModelLimits): ModelEntry = ModelRegistry.PARAKEET.copy(limits = limits)

    private fun breachOf(archive: ByteArray, limits: ModelLimits = roomy): ArchiveBreach? {
        val path = tmp.newFolder().toPath().resolve("archive.part")
        Files.write(path, archive)
        return ArchiveCheck().firstBreach(path, entry(limits))
    }

    private fun passes(label: String, items: List<TarItem>, limits: ModelLimits = roomy) =
        assertEquals("$label must pass", null, breachOf(TarFixtures.archive(items), limits))

    private fun refused(breach: ArchiveBreach, label: String, items: List<TarItem>, limits: ModelLimits = roomy) =
        assertEquals(label, breach, breachOf(TarFixtures.archive(items), limits))

    @Test
    fun `the archive every test starts from passes`() {
        passes("the plain archive", good)
        passes("a leading dot-slash on every name", good.map { TarItem("./" + it.name, it.kind, it.content) })
    }

    // Names

    @Test
    fun `an absolute path is refused`() {
        refused(ArchiveBreach.ABSOLUTE_PATH, "an absolute name", good + file("/top/x"))
    }

    @Test
    fun `a parent segment is refused`() {
        for (name in listOf("top/../x", "../top/x", "top/a/..")) {
            refused(ArchiveBreach.PARENT_SEGMENT, name, good + file(name))
        }
    }

    @Test
    fun `a name with a character or a segment the phone refuses is refused`() {
        val bad = mapOf(
            "a control character" to "top/a\u0001b",
            "a letter outside ASCII" to "top/a\u00e9",
            "a backslash" to "top/a\\b",
            "an empty segment" to "top//x",
            "a dot segment" to "top/./x",
        )
        for ((label, name) in bad) refused(ArchiveBreach.BAD_NAME, label, good + file(name))
    }

    @Test
    fun `a name over 128 characters is refused`() {
        passes("128 characters", good + file("top/" + "n".repeat(124)))
        refused(ArchiveBreach.PATH_TOO_LONG, "129 characters", good + file("top/" + "n".repeat(125)))
        refused(ArchiveBreach.PATH_TOO_LONG, "the leading dot-slash counts", good + file("./top/" + "n".repeat(123)))
    }

    @Test
    fun `a path deeper than the limit is refused`() {
        passes("four segments", good + file("top/a/b/x"))
        refused(ArchiveBreach.TOO_DEEP, "five segments", good + file("top/a/b/c/x"))
    }

    @Test
    fun `a second top folder is refused`() {
        refused(ArchiveBreach.OUTSIDE_TOP, "a file below another top folder", good + file("other/x"))
        refused(ArchiveBreach.OUTSIDE_TOP, "another top folder alone", good + folder("other/"))
        refused(ArchiveBreach.OUTSIDE_TOP, "the same name in another case", good + file("Top/x"))
    }

    @Test
    fun `a file beside the top folder is refused`() {
        refused(ArchiveBreach.OUTSIDE_TOP, "a bare file at the end", good + file("top.txt"))
        refused(ArchiveBreach.OUTSIDE_TOP, "a bare file with the name of the top folder", listOf(file("top")) + good.drop(1))
    }

    @Test
    fun `a repeated name is refused`() {
        refused(ArchiveBreach.REPEATED_NAME, "a named file twice", good + file("top/tokens.txt"))
        refused(ArchiveBreach.REPEATED_NAME, "differs only by case", good + file("top/Tokens.txt"))
        refused(ArchiveBreach.REPEATED_NAME, "a folder listed twice", good + folder("top/"))
        passes("the same file name in another folder", good + file("top/sub/tokens.txt"))
    }

    // Kinds, sizes and headers

    @Test
    fun `a link is refused`() {
        refused(ArchiveBreach.NOT_REGULAR, "a symbolic link", good + TarItem("top/x", '2'))
        refused(ArchiveBreach.NOT_REGULAR, "a hard link", good + TarItem("top/x", '1'))
    }

    @Test
    fun `a device a pipe and an unknown kind are refused`() {
        for (kind in listOf('3', '4', '6', 'S', 'Z')) {
            refused(ArchiveBreach.NOT_REGULAR, "kind $kind", good + TarItem("top/x", kind))
        }
    }

    @Test
    fun `a sparse file that calls itself a plain file is refused`() {
        refused(ArchiveBreach.NOT_REGULAR, "sparse by its PAX record", good + TarFixtures.pax("GNU.sparse.size", "40") + file("top/x"))
        passes("the same entry with a harmless PAX record", good + TarFixtures.pax("comment", "40") + file("top/x"))
    }

    @Test
    fun `a folder that carries data is refused`() {
        refused(ArchiveBreach.NOT_REGULAR, "a plain kind with a folder's name", good + file("top/x/"))
    }

    @Test
    fun `an entry over the entry limit is refused`() {
        val limits = roomy.copy(maxEntryBytes = 2000L)
        passes("2000 bytes", good + file("top/x", 2000), limits)
        refused(ArchiveBreach.ENTRY_TOO_LARGE, "2001 bytes, in a file the phone does not use", good + file("top/x", 2001), limits)
        val promised = TarItem("top/x", declaredSize = 8_000_000_000L)
        refused(ArchiveBreach.ENTRY_TOO_LARGE, "8 GB in the header and no data behind it", good + promised, limits)
    }

    @Test
    fun `a damaged header is refused`() {
        refused(ArchiveBreach.DAMAGED_HEADER, "a wrong header checksum", good + TarItem("top/x", badChecksum = true))
    }

    // Counts and totals

    @Test
    fun `more entries than the limit are refused`() {
        passes("five entries, folders counted", good, roomy.copy(maxEntries = 5))
        refused(ArchiveBreach.TOO_MANY_ENTRIES, "one entry more", good + file("top/x"), roomy.copy(maxEntries = 5))
    }

    @Test
    fun `a decompressed stream over the limit is refused`() {
        val length = TarFixtures.tar(good).size.toLong()
        passes("exactly the limit", good, roomy.copy(maxStreamBytes = length))
        refused(ArchiveBreach.STREAM_TOO_LARGE, "one byte over", good, roomy.copy(maxStreamBytes = length - 1))
    }

    @Test
    fun `an entry that is only skipped counts for the stream limit`() {
        val limits = roomy.copy(maxStreamBytes = 50_000L)
        refused(ArchiveBreach.STREAM_TOO_LARGE, "60000 bytes in a file the phone does not use", good + file("top/x", 60_000), limits)
    }

    @Test
    fun `named files over the written limit are refused`() {
        passes("exactly the limit, the other file not counted", good + file("top/x", 900), roomy.copy(maxWrittenBytes = 160L))
        refused(ArchiveBreach.WRITTEN_TOO_LARGE, "one byte over", good, roomy.copy(maxWrittenBytes = 159L))
    }

    // The four named files

    @Test
    fun `a missing named file is refused`() {
        for (name in names) refused(ArchiveBreach.MISSING_FILE, "without $name", good.filterNot { it.name == "top/$name" })
        val deeper = good.filterNot { it.name == "top/tokens.txt" } + file("top/sub/tokens.txt")
        refused(ArchiveBreach.MISSING_FILE, "a named file one folder too deep", deeper)
        val asFolder = good.filterNot { it.name == "top/tokens.txt" } + folder("top/tokens.txt/")
        refused(ArchiveBreach.MISSING_FILE, "a folder with the name of the file", asFolder)
    }

    @Test
    fun `an empty named file is refused`() {
        for (name in names) refused(ArchiveBreach.EMPTY_FILE, "$name empty", good.map { if (it.name == "top/$name") file(it.name, 0) else it })
        passes("an empty file the phone does not use", good + file("top/x", 0))
    }

    // The end

    @Test
    fun `an archive without its end marker is refused`() {
        for (blocks in 0..1) {
            assertEquals("$blocks zero blocks", ArchiveBreach.NO_END_MARKER, breachOf(TarFixtures.bz2(TarFixtures.tar(good, blocks))))
        }
        assertEquals("padded to a whole record", null, breachOf(TarFixtures.bz2(TarFixtures.tar(good, 13))))
    }

    @Test
    fun `an entry of zero bytes at the end is no end marker`() {
        val zeros = good + TarItem("top/x", content = ByteArray(4 * TarFixtures.BLOCK))
        assertEquals("no zero block behind it", ArchiveBreach.NO_END_MARKER, breachOf(TarFixtures.bz2(TarFixtures.tar(zeros, 0))))
        passes("the same entry with the marker", zeros)
    }

    @Test
    fun `data behind the end marker is refused`() {
        val hidden = TarFixtures.tar(good) + TarFixtures.tar(listOf(file("evil/x")))
        assertEquals("a second tar in the same stream", ArchiveBreach.TRAILING_DATA, breachOf(TarFixtures.bz2(hidden)))
        val afterOneBlock = TarFixtures.tar(good, 1) + TarFixtures.tar(listOf(file("evil/x")))
        assertEquals("an entry behind one zero block", ArchiveBreach.TRAILING_DATA, breachOf(TarFixtures.bz2(afterOneBlock)))
    }

    @Test
    fun `bytes behind the compressed stream are refused`() {
        val archive = TarFixtures.archive(good)
        assertEquals("one zero byte", ArchiveBreach.TRAILING_DATA, breachOf(archive + byteArrayOf(0)))
        assertEquals("a second compressed stream", ArchiveBreach.TRAILING_DATA, breachOf(archive + TarFixtures.bz2(ByteArray(512))))
    }

    @Test
    fun `an archive that cannot be read to its end is refused`() {
        val archive = TarFixtures.archive(good)
        assertEquals("the end of the compressed stream is cut", ArchiveBreach.UNREADABLE, breachOf(archive.copyOf(archive.size - 10)))
        val cutBody = TarFixtures.tar(good, 0).copyOf(TarFixtures.tar(good, 0).size - TarFixtures.BLOCK + 20)
        assertEquals("the last file is cut", ArchiveBreach.UNREADABLE, breachOf(TarFixtures.bz2(cutBody)))
        assertEquals("not a bzip2 file", ArchiveBreach.UNREADABLE, breachOf("plain text".toByteArray()))
        assertEquals("an empty file", ArchiveBreach.UNREADABLE, breachOf(ByteArray(0)))
    }

    @Test
    fun `an archive the library fails on without an IOException is refused`() {
        val failing = object : InputStream() {
            override fun read(): Int = throw IllegalStateException("library")
        }
        assertEquals(ArchiveBreach.UNREADABLE, ArchiveCheck { failing }.firstBreach(tmp.root.toPath(), entry(roomy)))
    }
}
