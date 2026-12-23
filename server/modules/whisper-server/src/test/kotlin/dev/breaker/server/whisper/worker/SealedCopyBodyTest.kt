package dev.breaker.server.whisper.worker

import dev.breaker.shared.api.sync.SyncBody
import dev.breaker.shared.api.sync.SyncBodyCodec
import dev.breaker.shared.api.sync.SyncSource
import java.security.KeyPairGenerator
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// The body of the owner's sealed copy: each value and each edge, read back by the strict decoder of
// the shared contract, and the size limit of the sealer on a whole body.
internal class SealedCopyBodyTest {

    private val createdAtMs = 1_800_000_000_123L

    private fun decoded(text: String, durationMs: Long = 1500L): SyncBody =
        SyncBodyCodec.decodeStrictServerBody(sealedCopyBody(text, durationMs, createdAtMs))

    private fun segmentsEndingAt(vararg ends: Double): List<TranscriptionSegment> =
        ends.map { end -> TranscriptionSegment(0.0, end, "x") }

    private fun parsedDuration(member: String): Double? =
        checkNotNull(TranscriptionResponse.parse("{\"text\":\"a\"$member}")) { "whisper-server: the answer must parse" }.durationSeconds

    @Test
    fun `the body is the six keys in order with the server as source and model`() {
        assertEquals(
            "whisper-server: the exact bytes of the body",
            "{\"v\":1,\"text\":\"hi\",\"source\":\"server\",\"model\":\"server\",\"duration_ms\":1500," +
                "\"created_at\":\"2027-01-15T08:00:00.123Z\"}",
            sealedCopyBody("hi", 1500L, createdAtMs).decodeToString(),
        )
        assertEquals(
            "whisper-server: the strict decoder reads the same fields",
            SyncBody("hi", SyncSource.SERVER, "server", 1500L, createdAtMs),
            decoded("hi"),
        )
    }

    @Test
    fun `the service duration is rounded to milliseconds and wins over the segments`() {
        assertEquals("whisper-server: rounded up", 4568L, sealedCopyDurationMs(4.5678, segmentsEndingAt(3.9)))
        assertEquals("whisper-server: rounded down", 4567L, sealedCopyDurationMs(4.5672, emptyList()))
        assertEquals("whisper-server: zero is usable", 0L, sealedCopyDurationMs(0.0, segmentsEndingAt(3.9)))
    }

    @Test
    fun `a missing or unusable duration takes the end of the last segment`() {
        val segments = segmentsEndingAt(9.0, 3.9)
        for (duration in listOf(null, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 1.0e300, 9.1e12)) {
            assertEquals("whisper-server: duration $duration", 3900L, sealedCopyDurationMs(duration, segments))
        }
    }

    @Test
    fun `with no usable duration and no usable segment end the duration is zero`() {
        assertEquals("whisper-server: no segment", 0L, sealedCopyDurationMs(null, emptyList()))
        for (end in listOf(-2.0, Double.NaN, 1.0e300)) {
            assertEquals("whisper-server: segment end $end", 0L, sealedCopyDurationMs(null, segmentsEndingAt(end)))
        }
    }

    @Test
    fun `only a number is read as the service duration`() {
        assertEquals("whisper-server: a number", 2.5, parsedDuration(",\"duration\":2.5"))
        assertEquals("whisper-server: a negative number is read as it is", -1.0, parsedDuration(",\"duration\":-1"))
        assertNull("whisper-server: no member", parsedDuration(""))
        assertNull("whisper-server: the word NaN", parsedDuration(",\"duration\":NaN"))
        assertNull("whisper-server: a text", parsedDuration(",\"duration\":\"NaN\""))
        assertNull("whisper-server: a text holding a number", parsedDuration(",\"duration\":\"2.5\""))
        assertNull("whisper-server: null", parsedDuration(",\"duration\":null"))
    }

    @Test
    fun `an empty text gives a valid body with an empty text`() {
        assertEquals("whisper-server: the empty text", "", decoded("").text)
    }

    @Test
    fun `half a surrogate pair becomes the replacement character and a whole pair stays`() {
        assertEquals("whisper-server: a lone high half", "a\uFFFDb", decoded("a\uD83Db").text)
        assertEquals("whisper-server: a lone low half", "a\uFFFDb", decoded("a\uDE00b").text)
        assertEquals("whisper-server: a high half at the end", "a\uFFFD", decoded("a\uD83D").text)
        assertEquals("whisper-server: halves in the wrong order", "\uFFFD\uFFFD", decoded("\uDE00\uD83D").text)
        assertEquals("whisper-server: a whole pair", "a\uD83D\uDE00b", decoded("a\uD83D\uDE00b").text)
    }

    @Test
    fun `quotes, backslashes, line breaks and emoji are read back as written`() {
        val text = "say \"yes\", then \\ and\nnext\r\n\ttab \uD83D\uDE00 \u4E00 \u0001"
        assertEquals("whisper-server: the same text", text, decoded(text).text)
    }

    @Test
    fun `a body at the limit gets a copy and a body one byte above gets none`() {
        val pair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val encoded = pair.public.encoded
        val key = Base64.getEncoder().encodeToString(encoded.copyOfRange(encoded.size - 32, encoded.size))
        val sealer = BoxResultSealer(log = { _ -> })
        val overhead = sealedCopyBody("", 0L, createdAtMs).size
        val atLimit = sealedCopyBody("a".repeat(524_288 - overhead), 0L, createdAtMs)
        val above = sealedCopyBody("a".repeat(524_289 - overhead), 0L, createdAtMs)

        assertEquals("whisper-server: the body at the limit", 524_288, atLimit.size)
        assertEquals("whisper-server: the body above the limit", 524_289, above.size)
        val copy = sealer.sealFor(7L, key, atLimit.decodeToString())
        assertNotNull("whisper-server: a body at the limit gets a copy", copy)
        assertEquals("whisper-server: the box at the limit", 524_336, Base64.getDecoder().decode(copy!!.sealedB64).size)
        assertNull("whisper-server: a body above the limit gets no copy", sealer.sealFor(7L, key, above.decodeToString()))
    }
}
