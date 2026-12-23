package dev.breaker.server.whisper.worker

import dev.breaker.dictation.seal.SealedBox
import dev.breaker.server.whisper.jobs.SealedCopy
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real [BoxResultSealer], with the shared seal module underneath. Every success test opens its
 * own copy with the seal module's opener, so the content is proven and not only the size.
 */
internal class ResultSealerTest {

    /** A recipient key pair made at run time; the raw 32-byte keys are the last 32 bytes of each encoding. */
    private class RecipientKeys(val publicKey: ByteArray, val privateKey: ByteArray)

    private fun recipientKeys(): RecipientKeys {
        val pair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val publicEncoded = pair.public.encoded
        val privateEncoded = pair.private.encoded
        assertTrue("whisper-server: the X25519 public key encoding must hold 32 raw bytes", publicEncoded.size >= 32)
        assertTrue("whisper-server: the X25519 private key encoding must hold 32 raw bytes", privateEncoded.size >= 32)
        return RecipientKeys(
            publicEncoded.copyOfRange(publicEncoded.size - 32, publicEncoded.size),
            privateEncoded.copyOfRange(privateEncoded.size - 32, privateEncoded.size),
        )
    }

    private fun textOf(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun sealerWith(
        lines: MutableList<String>,
        forwardId: () -> String = { UUID(1L, 1L).toString() },
    ): BoxResultSealer = BoxResultSealer(newForwardId = forwardId, log = { line -> lines.add(line) })

    private fun copyOf(sealer: ResultSealer, keys: RecipientKeys, result: String): SealedCopy =
        checkNotNull(sealer.sealFor(7L, textOf(keys.publicKey), result)) { "whisper-server: the copy must not be null" }

    private fun openCopy(copy: SealedCopy, privateKey: ByteArray): ByteArray =
        SealedBox().open(Base64.getDecoder().decode(copy.sealedB64), privateKey)

    /** The intake body the forwarder sends: the three members around the sealed text. */
    private fun intakeBody(accountId: Long, copy: SealedCopy): String =
        "{\"account_id\":" + accountId + ",\"job_id\":\"" + copy.forwardId + "\",\"sealed_b64\":\"" + copy.sealedB64 + "\"}"

    @Test
    fun `a 1-byte result seals to a 49-byte box and 68 characters that open back to the byte`() {
        val keys = recipientKeys()
        val lines = ArrayList<String>()
        val copy = copyOf(sealerWith(lines), keys, "x")
        assertEquals("whisper-server: the box must be 49 bytes", 49, Base64.getDecoder().decode(copy.sealedB64).size)
        assertEquals("whisper-server: the text must be 68 characters", 68, copy.sealedB64.length)
        assertEquals("whisper-server: the copy must open back to the byte", "x", String(openCopy(copy, keys.privateKey), Charsets.UTF_8))
        assertTrue("whisper-server: a success writes no log line", lines.isEmpty())
    }

    @Test
    fun `a JSON result with multi-byte characters seals and opens back to the same string`() {
        val keys = recipientKeys()
        val text = "{\"text\":\"café 一 😀\"}"
        val copy = copyOf(sealerWith(ArrayList()), keys, text)
        assertEquals("whisper-server: the copy must open back to the same string", text, String(openCopy(copy, keys.privateKey), Charsets.UTF_8))
    }

    @Test
    fun `a result of exactly 524288 bytes seals and its body fits the intake cap with a 6-digit and an 18-digit account id`() {
        val keys = recipientKeys()
        val lines = ArrayList<String>()
        val copy = copyOf(sealerWith(lines), keys, "a".repeat(524_288))
        assertEquals("whisper-server: the box must be 524336 bytes", 524_336, Base64.getDecoder().decode(copy.sealedB64).size)
        assertEquals("whisper-server: the text must be 699116 characters", 699_116, copy.sealedB64.length)
        assertEquals("whisper-server: the copy must open back to 524288 bytes", 524_288, openCopy(copy, keys.privateKey).size)
        for (accountId in listOf(123_456L, 999_999_999_999_999_999L)) {
            val body = intakeBody(accountId, copy)
            assertTrue("whisper-server: the intake body for account $accountId must be at most 1048576 bytes, was ${body.length}", body.length <= 1_048_576)
        }
        assertTrue("whisper-server: a success writes no log line", lines.isEmpty())
    }

    @Test
    fun `the plaintext cap constant is 524288 bytes`() {
        assertEquals("whisper-server: the plaintext cap is 524288 bytes", 524_288, SEALED_PLAINTEXT_MAX_BYTES)
    }

    @Test
    fun `a result one byte over 524288 gets no copy and one line that names SealRefused and the byte count`() {
        val lines = ArrayList<String>()
        val copy = sealerWith(lines).sealFor(7L, textOf(recipientKeys().publicKey), "a".repeat(524_289))
        assertNull("whisper-server: a result one byte over the cap must get no copy", copy)
        assertEquals("whisper-server: one line with the class name and the byte count", listOf("sealed copy refused (SealRefused), result bytes 524289"), lines)
    }

    @Test
    fun `a result of 786320 bytes gets no copy and one line that names SealRefused and the byte count`() {
        val lines = ArrayList<String>()
        val copy = sealerWith(lines).sealFor(7L, textOf(recipientKeys().publicKey), "a".repeat(786_320))
        assertNull("whisper-server: a result of 786320 bytes must get no copy", copy)
        assertEquals("whisper-server: one line for the refusal", listOf("sealed copy refused (SealRefused), result bytes 786320"), lines)
    }

    @Test
    fun `174762 three-byte characters and two ASCII bytes are 524288 bytes and seal, and one ASCII byte more gets no copy`() {
        val keys = recipientKeys()
        val lines = ArrayList<String>()
        val cjk = "一".repeat(174_762) + "aa"
        assertEquals("whisper-server: the test text must be 524288 UTF-8 bytes", 524_288, cjk.toByteArray(Charsets.UTF_8).size)
        val copy = copyOf(sealerWith(lines), keys, cjk)
        assertEquals("whisper-server: the box must be 524336 bytes", 524_336, Base64.getDecoder().decode(copy.sealedB64).size)
        assertNull("whisper-server: 524289 UTF-8 bytes must get no copy", sealerWith(lines).sealFor(7L, textOf(keys.publicKey), cjk + "a"))
        assertEquals("whisper-server: one line for the refusal", listOf("sealed copy refused (SealRefused), result bytes 524289"), lines)
    }

    @Test
    fun `400000 CJK characters are over the cap in UTF-8 bytes and get no copy`() {
        val lines = ArrayList<String>()
        val copy = sealerWith(lines).sealFor(7L, textOf(recipientKeys().publicKey), "一".repeat(400_000))
        assertNull("whisper-server: 400000 characters of 3 bytes each must get no copy", copy)
        assertEquals("whisper-server: one line with the UTF-8 byte count", listOf("sealed copy refused (SealRefused), result bytes 1200000"), lines)
    }

    @Test
    fun `an empty result returns null and writes exactly one line with the class name and the byte count`() {
        val lines = ArrayList<String>()
        assertNull("whisper-server: an empty result must get no copy", sealerWith(lines).sealFor(7L, textOf(recipientKeys().publicKey), ""))
        assertEquals("whisper-server: one line", listOf("sealed copy refused (SealRefused), result bytes 0"), lines)
    }

    @Test
    fun `a key that is not base64 returns null and writes one line that names IllegalArgumentException`() {
        val lines = ArrayList<String>()
        assertNull("whisper-server: a key that is not base64 must get no copy", sealerWith(lines).sealFor(7L, "not base64 at all!", "hello"))
        assertEquals("whisper-server: one line", listOf("sealed copy refused (IllegalArgumentException), result bytes 5"), lines)
    }

    @Test
    fun `a key that decodes to 31 or 33 bytes returns null and writes one SealRefused line each`() {
        for (size in listOf(31, 33)) {
            val lines = ArrayList<String>()
            val key = textOf(ByteArray(size) { 1 })
            assertNull("whisper-server: a $size-byte key must get no copy", sealerWith(lines).sealFor(7L, key, "hello"))
            assertEquals("whisper-server: a $size-byte key writes one SealRefused line", listOf("sealed copy refused (SealRefused), result bytes 5"), lines)
        }
    }

    @Test
    fun `a key that decodes but is not canonical base64 returns null and writes one SealRefused line`() {
        val canonical = textOf(recipientKeys().publicKey)
        // The third data character of the last group carries two padding bits that must be zero:
        // setting the lowest one keeps the same 32 bytes but changes the text.
        val standard = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val nonCanonical = canonical.substring(0, 42) + standard[standard.indexOf(canonical[42]) + 1] + canonical.substring(43)
        assertTrue("whisper-server: the test key must differ from its canonical text", nonCanonical != canonical)
        val lines = ArrayList<String>()
        assertNull("whisper-server: a non-canonical key must get no copy", sealerWith(lines).sealFor(7L, nonCanonical, "hello"))
        assertEquals("whisper-server: one line", listOf("sealed copy refused (SealRefused), result bytes 5"), lines)
    }

    @Test
    fun `an all-zero key returns null and writes one SealRefused line`() {
        val lines = ArrayList<String>()
        assertNull("whisper-server: an all-zero key must get no copy", sealerWith(lines).sealFor(7L, textOf(ByteArray(32)), "hello"))
        assertEquals("whisper-server: one line", listOf("sealed copy refused (SealRefused), result bytes 5"), lines)
    }

    @Test
    fun `every copy carries the injected canonical forward id and the account id, and two seals of one result differ`() {
        val keys = recipientKeys()
        var calls = 0L
        val sealer = sealerWith(ArrayList()) {
            calls += 1
            UUID(calls, calls).toString()
        }
        val first = copyOf(sealer, keys, "same result")
        val second = copyOf(sealer, keys, "same result")
        assertEquals("whisper-server: the first forward id from the injected source", UUID(1L, 1L).toString(), first.forwardId)
        assertEquals("whisper-server: the second forward id from the injected source", UUID(2L, 2L).toString(), second.forwardId)
        assertEquals("whisper-server: the account id given to the sealer", 7L, first.accountId)
        assertTrue("whisper-server: two seals of one result must differ, the ephemeral key is fresh", first.sealedB64 != second.sealedB64)
    }

    @Test
    fun `no log line holds the marker result, the key text, the marker key, a marker from a throwing id source, the forward id or the sealed text`() {
        val keys = recipientKeys()
        val keyText = textOf(keys.publicKey)
        val marker = "MARKER-RESULT-7d2"
        val lines = ArrayList<String>()
        val copy = copyOf(sealerWith(lines), keys, marker)
        val refused = sealerWith(lines).sealFor(7L, keyText, marker + "a".repeat(786_310))
        assertNull("whisper-server: the oversize marker result must get no copy", refused)
        assertNull("whisper-server: the marker key must get no copy", sealerWith(lines).sealFor(7L, "MARKER-KEY", marker))
        val throwingIds = sealerWith(lines) { throw IllegalStateException("MARKER-ID-9c1") }
        assertNull("whisper-server: an id source that throws must leave no copy", throwingIds.sealFor(7L, keyText, marker))
        assertEquals("whisper-server: three refusal lines, none of the success", 3, lines.size)
        for (line in lines) {
            for (secret in listOf(marker, keyText, "MARKER-KEY", "MARKER-ID-9c1", copy.forwardId, copy.sealedB64)) {
                assertTrue("whisper-server: a log line must never hold a secret: $line", !line.contains(secret))
            }
        }
    }
}
