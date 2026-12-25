package dev.breaker.server.modelmirror

import dev.breaker.shared.models.ModelRegistry
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream

/**
 * One entry of a test archive.
 *
 * @property declaredSize the size the header declares; the length of [content] unless a test bends it.
 * @property badChecksum true writes a header checksum that is wrong by one.
 */
internal class TarItem(
    val name: String,
    val kind: Char = '0',
    val content: ByteArray = ByteArray(0),
    val declaredSize: Long = content.size.toLong(),
    val badChecksum: Boolean = false,
)

/**
 * Small tar.bz2 archives, built in memory. The headers are written by hand, because a tar writer
 * tidies the names and sizes these tests need to bend. Every field is fixed, so the same entries
 * give the same bytes in every run.
 */
internal object TarFixtures {
    const val BLOCK = 512
    private const val NAME_FIELD = 100

    /** Entry names of the real archives, in archive order and below the top folder; "" is the top folder. */
    private val PARAKEET_NAMES = listOf(
        "", "joiner.int8.onnx", "encoder.int8.onnx", "README.md", "decoder.int8.onnx", "test_wavs/",
        "test_wavs/en.wav", "test_wavs/es.wav", "test_wavs/fr.wav", "test_wavs/de.wav", "tokens.txt", "bpe.vocab",
    )
    private val SMALL_NAMES = listOf(
        "", "notes.md", "test_wavs/", "test_wavs/trans.txt", "test_wavs/8k.wav", "test_wavs/1.wav",
        "test_wavs/0.wav", "joiner-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.onnx",
        "encoder-epoch-99-avg-1.onnx", "tokens.txt", "encoder-epoch-99-avg-1.int8.onnx", "README.md",
    )
    private val KEYWORD_NAMES = listOf(
        "", "bpe.model", "decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        "decoder-epoch-12-avg-2-chunk-16-left-64.onnx", "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        "encoder-epoch-12-avg-2-chunk-16-left-64.onnx", "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
        "joiner-epoch-12-avg-2-chunk-16-left-64.onnx", "keywords.txt", "keywords_raw.txt", "README.md",
        "test_wavs/", "test_wavs/0.wav", "test_wavs/1.wav", "test_wavs/test_keywords.txt", "test_wavs/trans.txt",
        "tokens.txt",
    )

    val PARAKEET_SHAPE: List<TarItem> = shape(ModelRegistry.PARAKEET.archiveName, PARAKEET_NAMES)
    val SMALL_SHAPE: List<TarItem> = shape(ModelRegistry.SMALL.archiveName, SMALL_NAMES)
    val KEYWORD_SHAPE: List<TarItem> = shape(ModelRegistry.KWS_GIGASPEECH_3M.archiveName, KEYWORD_NAMES)

    fun file(name: String, size: Int = 40): TarItem = TarItem(name, content = ByteArray(size) { (it % 100 + 1).toByte() })

    fun folder(name: String): TarItem = TarItem(name, kind = '5')

    /** A tar.bz2 of [items], ended as a tar program ends it. */
    fun archive(items: List<TarItem>): ByteArray = bz2(tar(items))

    /** The tar of [items]; two zero blocks are its end marker, a test may write fewer. */
    fun tar(items: List<TarItem>, endBlocks: Int = 2): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) {
            if (item.name.length > NAME_FIELD) {
                // A GNU long-name record carries a name that does not fit the header field.
                write(out, TarItem("././@LongLink", 'L', item.name.toByteArray(Charsets.UTF_8) + byteArrayOf(0)))
            }
            write(out, item)
        }
        out.write(ByteArray(endBlocks * BLOCK))
        return out.toByteArray()
    }

    /** One PAX record that applies to the entry after it. */
    fun pax(key: String, value: String): TarItem {
        val rest = " $key=$value\n"
        // The record begins with its own length, the digits of that length included.
        val length = (rest.length + 1..rest.length + 3).first { it.toString().length + rest.length == it }
        return TarItem("pax", 'x', "$length$rest".toByteArray(Charsets.US_ASCII))
    }

    fun bz2(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        BZip2CompressorOutputStream(out, 1).use { it.write(raw) }
        return out.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun shape(archiveName: String, names: List<String>): List<TarItem> {
        val top = archiveName.removeSuffix(".tar.bz2")
        return names.map { if (it.isEmpty() || it.endsWith("/")) folder("$top/$it") else file("$top/$it") }
    }

    private fun write(out: ByteArrayOutputStream, item: TarItem) {
        val header = ByteArray(BLOCK)
        fun put(at: Int, text: String) = text.toByteArray(Charsets.UTF_8).copyInto(header, at)
        put(0, item.name.take(NAME_FIELD))
        put(100, "0000644")
        put(108, "0000000")
        put(116, "0000000")
        put(124, item.declaredSize.toString(8).padStart(11, '0'))
        put(136, "00000000000")
        put(148, "        ")
        put(156, item.kind.toString())
        put(257, "ustar")
        put(263, "00")
        val sum = header.sumOf { it.toInt() and 0xff } + if (item.badChecksum) 1 else 0
        put(148, sum.toString(8).padStart(6, '0') + "\u0000 ")
        out.write(header)
        out.write(item.content)
        out.write(ByteArray((BLOCK - item.content.size % BLOCK) % BLOCK))
    }
}
