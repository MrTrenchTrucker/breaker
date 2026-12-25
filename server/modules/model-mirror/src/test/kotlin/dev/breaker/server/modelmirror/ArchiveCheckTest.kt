package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The order of the check (size, sha256, read-through), what it lets pass, and what a refusal tells. */
class ArchiveCheckTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** Opens the real file and counts the opens, the bytes read and the closes. */
    private class Reads : (Path) -> InputStream {
        var opens = 0
        var bytes = 0L
        var closes = 0

        override fun invoke(file: Path): InputStream {
            opens++
            return object : FilterInputStream(Files.newInputStream(file)) {
                override fun read(): Int = super.read().also { if (it >= 0) bytes++ }

                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) bytes += it }

                override fun close() {
                    closes++
                    super.close()
                }
            }
        }
    }

    private val good = TarFixtures.archive(TarFixtures.PARAKEET_SHAPE)
    private val goodSha256 = TarFixtures.sha256(good)
    private val reads = Reads()

    private fun stored(bytes: ByteArray): Path = tmp.newFolder().toPath().resolve("archive.part").also { Files.write(it, bytes) }

    private fun accept(entry: ModelEntry, bytes: ByteArray) =
        ArchiveCheck().check(stored(bytes), bytes.size.toLong(), TarFixtures.sha256(bytes), entry)

    private fun refusal(check: () -> Unit): MirrorFailure = assertThrows(MirrorFailure::class.java) { check() }

    @Test
    fun `an archive of the parakeet shape passes`() {
        accept(ModelRegistry.PARAKEET, good)
    }

    @Test
    fun `an archive of the small shape passes`() {
        accept(ModelRegistry.SMALL, TarFixtures.archive(TarFixtures.SMALL_SHAPE))
    }

    @Test
    fun `an archive of the keyword shape passes with the names and limits of the registry`() {
        accept(ModelRegistry.KWS_GIGASPEECH_3M, TarFixtures.archive(TarFixtures.KEYWORD_SHAPE))
    }

    @Test
    fun `an archive of another model is refused`() {
        val other = TarFixtures.archive(TarFixtures.SMALL_SHAPE)
        assertEquals(MirrorReason.UNPACK_REFUSED, refusal { accept(ModelRegistry.PARAKEET, other) }.reason)
    }

    @Test
    fun `a file of another size is refused before a byte is read`() {
        val file = stored(good)
        for (expected in listOf(good.size - 1L, good.size + 1L)) {
            val failure = refusal { ArchiveCheck(reads).check(file, expected, goodSha256, ModelRegistry.PARAKEET) }
            assertEquals("expected size $expected", MirrorReason.SIZE_MISMATCH, failure.reason)
        }
        assertEquals("opens", 0, reads.opens)
        assertEquals("bytes read", 0L, reads.bytes)
    }

    @Test
    fun `a file with another sha256 is refused before the read-through`() {
        val file = stored(good)
        val failure = refusal { ArchiveCheck(reads).check(file, good.size.toLong(), "0".repeat(64), ModelRegistry.PARAKEET) }
        assertEquals(MirrorReason.DIGEST_MISMATCH, failure.reason)
        assertEquals("opened once, for the hash", 1, reads.opens)
        assertEquals("the hash covers the whole file", good.size.toLong(), reads.bytes)
    }

    @Test
    fun `every opened stream is closed`() {
        ArchiveCheck(reads).check(stored(good), good.size.toLong(), goodSha256, ModelRegistry.PARAKEET)
        assertEquals("one open for the hash and one for the read-through", 2, reads.opens)
        assertEquals("closes", reads.opens, reads.closes)
    }

    @Test
    fun `a volume that cannot be read is a store failure and not a verdict on the bytes`() {
        val missing = tmp.root.toPath().resolve("not-there")
        assertEquals(MirrorReason.STORE_FAILED, refusal { ArchiveCheck().check(missing, 1L, goodSha256, ModelRegistry.PARAKEET) }.reason)
        val broken = ArchiveCheck { throw IOException("disk") }
        val failure = refusal { broken.check(stored(good), good.size.toLong(), goodSha256, ModelRegistry.PARAKEET) }
        assertEquals(MirrorReason.STORE_FAILED, failure.reason)
    }

    @Test
    fun `a refused archive tells the reason and nothing else`() {
        val bad = TarFixtures.archive(TarFixtures.PARAKEET_SHAPE + TarFixtures.file("secret-name/x"))
        val failure = refusal { accept(ModelRegistry.PARAKEET, bad) }
        assertEquals(MirrorReason.UNPACK_REFUSED, failure.reason)
        assertEquals("UNPACK_REFUSED", failure.message)
        assertNull("a cause could carry a name or a path", failure.cause)
    }

    @Test
    fun `an entry without files or limits is refused`() {
        val bare = ModelRegistry.PARAKEET
        for (entry in listOf(bare.copy(files = null), bare.copy(limits = null))) {
            assertEquals(MirrorReason.UNPACK_REFUSED, refusal { accept(entry, good) }.reason)
        }
    }

    @Test
    fun `nothing is written and the archive stays as it is`() {
        val file = stored(good)
        ArchiveCheck().check(file, good.size.toLong(), goodSha256, ModelRegistry.PARAKEET)
        assertEquals(listOf("archive.part"), file.parent.toFile().list()!!.toList())
        assertArrayEquals(good, Files.readAllBytes(file))
    }
}
