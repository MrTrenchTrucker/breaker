package dev.breaker.dictation.crypto

import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.SealedAgentResult
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.seal.SealRefused
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves [RecordKeysImpl.sealedConvertible] with the real [AccountKeyServiceImpl] and the libsodium
 * boxes of [UnsealBoxData]. False means that the box can never be converted; null means that this
 * cannot be told, so a broken opener must give null and never false. The seam tests put a
 * [BoxOpener] in place of the real one.
 */
class RecordKeysSealedConvertibleTest : CryptoServiceTestFixture() {
    private val boxKey = hex(UnsealBoxData.recipientPrivateKeyHex)
    private val otherKey = hex(UnsealBoxData.wrongRecipientPrivateKeyHex)

    /** Hands every call to [answer] and keeps the key arrays it is given and the arrays it gives back. */
    private class RecordingOpener(private val answer: BoxOpener) : BoxOpener {
        val keysGiven = mutableListOf<ByteArray>()
        val plainGiven = mutableListOf<ByteArray>()

        override fun open(box: ByteArray, recipientPrivateKey: ByteArray): ByteArray {
            keysGiven += recipientPrivateKey
            return answer.open(box, recipientPrivateKey).also { plainGiven += it }
        }
    }

    private fun realOpener() = BoxOpener { box, key -> SealedBoxOpener().open(box, key) }

    private fun vault(version: Int = 1, box: ByteArray = boxKey) = MemoryVault(dekBytes, box, version)

    private fun service(opener: SealedBoxOpener = SealedBoxOpener(), nonces: NonceSource = CountingNonces(nonceOne)) =
        AccountKeyServiceImpl(nonces, { size -> ByteArray(size) }, opener)

    private fun port(
        store: MemoryVault = vault(),
        opener: SealedBoxOpener = SealedBoxOpener(),
        nonces: NonceSource = CountingNonces(nonceOne),
    ) = RecordKeysImpl(service(opener, nonces), store)

    private fun validBox() = hex(UnsealBoxData.validBoxHex)

    private fun flippedTag() = validBox().also { it[32] = (it[32].toInt() xor 1).toByte() }

    private fun wrongFormBoxes() = listOf(
        UnsealBoxData.localBoxHex,
        UnsealBoxData.orderBoxHex,
        UnsealBoxData.nonUtf8BoxHex,
        UnsealBoxData.emptyBoxHex,
    )

    /** A server body in the strict form that is exactly [size] bytes long. */
    private fun serverBody(size: Int): ByteArray {
        val head = "{\"v\":1,\"text\":\""
        val tail = "\",\"source\":\"server\",\"model\":\"small\",\"duration_ms\":1500," +
            "\"created_at\":\"2026-11-11T12:00:00.000Z\"}"
        return (head + "a".repeat(size - head.length - tail.length) + tail).toByteArray(Charsets.US_ASCII)
    }

    private fun givingBody(size: Int) = SealedBoxOpener(BoxOpener { _, _ -> serverBody(size) })

    private fun allZero(arrays: List<ByteArray>) = arrays.all { array -> array.all { it == 0.toByte() } }

    @Test
    fun `a box to the current key with a server body can be converted`() {
        val v = vault()
        val nonces = CountingNonces(nonceOne)
        assertEquals("sealed convertible: a good box", true, port(v, nonces = nonces).sealedConvertible(validBox()))
        assertEquals("sealed convertible: no nonce is needed", 0, nonces.calls)
        assertTrue("sealed convertible: the key holder must be wiped", v.everyHolderWiped())
        assertNotNull("sealed convertible: and it converts", port().convertSealed(clientA, validBox()))
    }

    @Test
    fun `a box to another key cannot be converted`() {
        val v = vault(box = otherKey)
        assertEquals("sealed convertible: a box to another key", false, port(v).sealedConvertible(validBox()))
        assertTrue("sealed convertible: the key holder must be wiped", v.everyHolderWiped())
    }

    @Test
    fun `a box with a body of the wrong form cannot be converted`() {
        for (boxHex in wrongFormBoxes()) {
            assertNull("sealed convertible: the body must not convert", port().convertSealed(clientA, hex(boxHex)))
            assertEquals("sealed convertible: a wrong form", false, port().sealedConvertible(hex(boxHex)))
        }
    }

    @Test
    fun `the account key service answers false for a wrong form and does not throw`() {
        for (boxHex in wrongFormBoxes()) {
            val answer = service().sealedConvertible(SealedAgentResult(hex(boxHex)), BoxPrivateKey(boxKey.copyOf()))
            assertEquals("sealed convertible: the service answer for a wrong form", false, answer)
        }
    }

    @Test
    fun `the port answers a Boolean only`() {
        val method = RecordKeys::class.java.getMethod("sealedConvertible", ByteArray::class.java)
        assertEquals("sealed convertible: the return type", Boolean::class.javaObjectType, method.returnType)
    }

    @Test
    fun `a box of one byte over the size limit cannot be converted and is not opened`() {
        val recording = RecordingOpener(realOpener())
        val large = ByteArray(UNSEAL_BOX_MAX_BYTES + 1) { 1 }
        val answer = port(opener = SealedBoxOpener(recording)).sealedConvertible(large)
        assertEquals("sealed convertible: one byte over the limit", false, answer)
        assertEquals("sealed convertible: the opener must not see it", 0, recording.keysGiven.size)
    }

    @Test
    fun `a box larger than any cap cannot be converted`() {
        val huge = ByteArray(2 * 1024 * 1024) { 1 }
        assertEquals("sealed convertible: a huge box", false, port().sealedConvertible(huge))
    }

    @Test
    fun `a body exactly at the limit can be converted and one byte more cannot`() {
        val box = ByteArray(UNSEAL_BOX_MAX_BYTES) { 1 }
        val atLimit = givingBody(UNSEAL_PLAINTEXT_MAX_BYTES)
        assertEquals("sealed convertible: at the limit", true, port(opener = atLimit).sealedConvertible(box))
        assertNotNull("sealed convertible: and it converts", port(opener = atLimit).convertSealed(clientA, box))

        val over = givingBody(UNSEAL_PLAINTEXT_MAX_BYTES + 1)
        assertEquals("sealed convertible: over the limit", false, port(opener = over).sealedConvertible(box))
        assertNull("sealed convertible: and it does not convert", port(opener = over).convertSealed(clientA, box))
    }

    @Test
    fun `a damaged box, a short box or an empty box cannot be converted`() {
        assertEquals("sealed convertible: a flipped tag byte", false, port().sealedConvertible(flippedTag()))
        assertEquals("sealed convertible: 47 bytes", false, port().sealedConvertible(validBox().copyOf(47)))
        assertEquals("sealed convertible: one byte", false, port().sealedConvertible(ByteArray(1) { 1 }))
        assertEquals("sealed convertible: an empty box", false, port().sealedConvertible(ByteArray(0)))
    }

    @Test
    fun `no keys, version 0 or an unreadable store cannot be told`() {
        val large = ByteArray(UNSEAL_BOX_MAX_BYTES + 1) { 1 }
        for (box in listOf(validBox(), ByteArray(0), large)) {
            assertNull("sealed convertible: no keys", port(MemoryVault(null, null, 0)).sealedConvertible(box))
            assertNull("sealed convertible: version 0", port(vault(0)).sealedConvertible(box))
            val unreadable = vault().also { it.failReads = true }
            assertNull("sealed convertible: an unreadable store", port(unreadable).sealedConvertible(box))
        }
    }

    @Test
    fun `an opener that fails for every box gives null and not false`() {
        val refusing = SealedBoxOpener(BoxOpener { _, _ -> throw SealRefused() })
        assertNull("sealed convertible: refuses every box", port(opener = refusing).sealedConvertible(validBox()))
        val crashing = SealedBoxOpener(BoxOpener { _, _ -> throw IllegalStateException("broken") })
        assertNull("sealed convertible: crashes", port(opener = crashing).sealedConvertible(validBox()))
    }

    @Test
    fun `an opener that gives wrong bytes for the known box gives null`() {
        var calls = 0
        val wrong = SealedBoxOpener(
            BoxOpener { _, _ ->
                calls++
                if (calls == 1) throw SealRefused()
                ByteArray(12) { 9 }
            },
        )
        assertNull("sealed convertible: wrong bytes from the known box", port(opener = wrong).sealedConvertible(validBox()))
        assertEquals("sealed convertible: the refused box and then the known box", 2, calls)
    }

    @Test
    fun `the known box is opened only after a refusal, and keys and opened bytes are zeroed`() {
        val good = RecordingOpener(realOpener())
        assertEquals("sealed convertible: good", true, port(opener = SealedBoxOpener(good)).sealedConvertible(validBox()))
        assertEquals("sealed convertible: a box that opens is asked once", 1, good.keysGiven.size)
        assertTrue("sealed convertible: the key copy must be zeroed", allZero(good.keysGiven))
        assertTrue("sealed convertible: the opened bytes must be zeroed", allZero(good.plainGiven))

        val wrongForm = RecordingOpener(realOpener())
        val local = hex(UnsealBoxData.localBoxHex)
        assertEquals("sealed convertible: wrong form", false, port(opener = SealedBoxOpener(wrongForm)).sealedConvertible(local))
        assertEquals("sealed convertible: no known box after an open", 1, wrongForm.keysGiven.size)
        assertTrue("sealed convertible: the refused body must be zeroed", allZero(wrongForm.plainGiven))

        val refused = RecordingOpener(realOpener())
        assertEquals("sealed convertible: damaged", false, port(opener = SealedBoxOpener(refused)).sealedConvertible(flippedTag()))
        assertEquals("sealed convertible: the box and then the known box", 2, refused.keysGiven.size)
        assertEquals("sealed convertible: only the known box opens", 1, refused.plainGiven.size)
        assertTrue("sealed convertible: both key arrays must be zeroed", allZero(refused.keysGiven))
        assertTrue("sealed convertible: the known bytes must be zeroed", allZero(refused.plainGiven))
    }

    @Test
    fun `the caller's array is not written to`() {
        for (box in listOf(validBox(), flippedTag())) {
            val given = box.copyOf()
            port().sealedConvertible(given)
            assertArrayEquals("sealed convertible: the caller's box must not change", box, given)
        }
    }
}
