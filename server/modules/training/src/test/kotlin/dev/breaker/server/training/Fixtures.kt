package dev.breaker.server.training

import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.server.training.http.TokenAnswer
import dev.breaker.server.training.http.TokenCheck
import dev.breaker.server.training.model.ArchiveCheck
import dev.breaker.server.training.store.TrainingStore
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream

/** Test builders shared by the module's tests. Nothing here is shipped. */
internal object Fixtures {

    /** A WAV of [frames] 16-bit frames; the format fields can be bent to make a bad clip. */
    fun wav(
        frames: Int = 8000,
        rate: Int = 16_000,
        channels: Int = 1,
        bits: Int = 16,
        format: Int = 1,
    ): ByteArray {
        val dataSize = frames * channels * (bits / 8)
        val b = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort())
        b.putInt(rate).putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
        b.put("data".toByteArray()).putInt(dataSize)
        repeat(dataSize) { b.put((it % 7).toByte()) }
        return b.array()
    }

    /** The phone's tokens.txt shape, covering every fixed-phrase token. */
    fun tokensText(tokens: Collection<String> = ArchiveCheck.PHRASE_TOKENS): String =
        tokens.mapIndexed { i, t -> "$t $i" }.joinToString("\n", postfix = "\n")

    /** One tar entry: a name, its bytes, or a link / folder. */
    data class Entry(val name: String, val bytes: ByteArray = ByteArray(0), val link: String? = null, val dir: Boolean = false)

    /** The four model files one folder deep, as a good trainer writes them. */
    fun goodEntries(folder: String = "user-kws"): List<Entry> = listOf(
        Entry("$folder/", dir = true),
        Entry("$folder/${ArchiveCheck.ENCODER}", ByteArray(1000) { 1 }),
        Entry("$folder/${ArchiveCheck.DECODER}", ByteArray(500) { 2 }),
        Entry("$folder/${ArchiveCheck.JOINER}", ByteArray(300) { 3 }),
        Entry("$folder/${ArchiveCheck.TOKENS}", tokensText().toByteArray()),
    )

    fun archive(entries: List<Entry> = goodEntries()): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for (e in entries) {
                val entry = when {
                    e.link != null -> TarArchiveEntry(e.name, TarArchiveEntry.LF_SYMLINK).also { it.linkName = e.link }
                    e.dir -> TarArchiveEntry(e.name.trimEnd('/') + "/")
                    else -> TarArchiveEntry(e.name, true).also { it.size = e.bytes.size.toLong() }
                }
                // A fixed time: the default is the clock, so two calls a second apart built different bytes
                // and a test that compares two calls of this function failed one run in a while.
                entry.setModTime(java.util.Date(0L))
                tar.putArchiveEntry(entry)
                if (e.link == null && !e.dir) tar.write(e.bytes)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    fun store(): Pair<TrainingStore, TrainingDatabase> {
        val db = TrainingDatabase.open(":memory:")
        val n = AtomicInteger()
        return TrainingStore(db) { "job-${n.incrementAndGet()}" } to db
    }
}

/** A token check that answers from a fixed table: token text -> answer. Unknown tokens are not live. */
internal class FakeTokens(private val table: Map<String, TokenAnswer>) : TokenCheck {
    val uses = AtomicInteger()
    val peeks = AtomicInteger()

    override suspend fun use(token: String): TokenAnswer {
        uses.incrementAndGet()
        return table[token] ?: TokenAnswer.NotLive
    }

    override suspend fun peek(token: String): TokenAnswer {
        peeks.incrementAndGet()
        return table[token] ?: TokenAnswer.NotLive
    }

    companion object {
        const val ALICE = "tok-alice"
        const val BOB = "tok-bob"
        const val AGENT = "tok-agent"
        const val BROKEN = "tok-broken"
        const val ALICE_ID = 11L
        const val BOB_ID = 22L

        fun standard(): FakeTokens = FakeTokens(
            mapOf(
                ALICE to TokenAnswer.Live(ALICE_ID, "session"),
                BOB to TokenAnswer.Live(BOB_ID, "session"),
                AGENT to TokenAnswer.Live(ALICE_ID, "agent"),
                BROKEN to TokenAnswer.Unavailable,
            ),
        )
    }
}
