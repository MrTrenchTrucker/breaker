package dev.breaker.dictation.crypto

import dev.breaker.dictation.core.model.CryptoRefused
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Unit tests for the versioned previous-DEK AAD helper. */
class PrevDekVersionedAadTest {

    private val LABEL = "breaker-prev-dek-v2"

    /** Encodes bytes as lowercase hex, two digits per byte. */
    private fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        return joinToString("") { b ->
            val v = b.toInt() and 0xff
            "" + digits[v shr 4] + digits[v and 0x0f]
        }
    }

    @Test
    fun `version 3 produces correct AAD bytes`() {
        val aad = previousDekVersionedAad(3)
        val expected = (LABEL + "\u000A" + "3").toByteArray(Charsets.US_ASCII)
        assertArrayEquals(expected, aad)
        assertEquals("627265616b65722d707265762d64656b2d76320a33", aad.toHex())
        assertEquals(LABEL.length + 1 + 1, aad.size) // 19 + 1 + 1 = 21
    }

    @Test
    fun `version 12 produces correct AAD bytes (two digits)`() {
        val aad = previousDekVersionedAad(12)
        val expected = (LABEL + "\u000A" + "12").toByteArray(Charsets.US_ASCII)
        assertArrayEquals(expected, aad)
        assertEquals("627265616b65722d707265762d64656b2d76320a3132", aad.toHex())
        assertEquals(LABEL.length + 1 + 2, aad.size) // 19 + 1 + 2 = 22
    }

    @Test
    fun `version 1 produces correct AAD bytes`() {
        val aad = previousDekVersionedAad(1)
        val expected = (LABEL + "\u000A" + "1").toByteArray(Charsets.US_ASCII)
        assertArrayEquals(expected, aad)
    }

    @Test
    fun `version 0 throws CryptoRefused`() {
        assertThrows(CryptoRefused::class.java) { previousDekVersionedAad(0) }
    }

    @Test
    fun `negative version throws CryptoRefused`() {
        assertThrows(CryptoRefused::class.java) { previousDekVersionedAad(-1) }
        assertThrows(CryptoRefused::class.java) { previousDekVersionedAad(-100) }
    }

    @Test
    fun `never returns empty array`() {
        val aad = previousDekVersionedAad(1)
        assertEquals(LABEL.length + 1 + 1, aad.size) // at least 21 bytes
        assertEquals(LABEL.length + 1 + 2, previousDekVersionedAad(10).size)
        assertEquals(LABEL.length + 1 + 3, previousDekVersionedAad(100).size)
    }

    @Test
    fun `AAD differs from old constant AAD`() {
        val oldAad = PREVIOUS_DEK_AAD_TEXT.toByteArray(Charsets.US_ASCII) // "breaker-prev-dek-v1"
        val newAad = previousDekVersionedAad(1)
        assertEquals(LABEL.length, oldAad.size) // 19 bytes
        assertEquals(LABEL.length + 2, newAad.size) // 21 bytes with version
        assertEquals("breaker-prev-dek-v1", oldAad.toString(Charsets.US_ASCII))
        assertEquals("breaker-prev-dek-v2\u000A1", newAad.toString(Charsets.US_ASCII))
    }
}
