package dev.breaker.dictation.crypto

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves [RecordKeysImpl]: the version it reports, `seal` and `open`, with the real
 * [AccountKeyServiceImpl] and real AES-256-GCM (ADR-006 P1, P2, P6).
 *
 * The expected frame of `seal` is framing vector one of [CryptoServiceTestFixture] (an independent
 * oracle, the python `cryptography` library): the record body text, client A, key version 1, the data
 * key pattern 0xA0 and nonce one. Its frame text is the standard padded base64 of
 * nonce || ciphertext || tag of that vector, written out here, not computed by the code under test.
 */
class RecordKeysImplTest : CryptoServiceTestFixture() {
    private val boxKey = hex(UnsealBoxData.recipientPrivateKeyHex)

    private val vectorOneFrame =
        "kJGSk5SVlpeYmZqbYt3a6OeL3C/ynbJxP0YJH/KZkpAH+Vfuwh0H+9IffRzCXsReNwY/9vHI0SSCZpJ1xLHJJSVTx7DTxT0q" +
            "ClHuC+AokIrIyx4en5BuI0SU+P9l64cEYvylmdi3KPbxhdVaedgJzjv9NY8aElM420uoZ+6uA0LolDxOpCDhGhW50szI" +
            "lKSbEG6IukDlfLHFHoPLCg=="

    private fun vault(version: Int = 1) = MemoryVault(dekBytes, boxKey, version)

    private fun port(vault: MemoryVault, nonces: NonceSource = CountingNonces(nonceOne)) =
        RecordKeysImpl(AccountKeyServiceImpl(nonces, { size -> ByteArray(size) }, SealedBoxOpener()), vault)

    private val body get() = r1Text.toByteArray(Charsets.UTF_8)

    private fun flipLastByte(frame: String): String {
        val bytes = Base64.getDecoder().decode(frame)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        return Base64.getEncoder().encodeToString(bytes)
    }

    @Test
    fun `the current key version is the stored version and the holder is wiped`() {
        val v = vault(3)
        assertEquals("record keys: the version must be the stored key version", 3, port(v).currentKeyVersion())
        assertTrue("record keys: the key holder read for the version must be wiped", v.everyHolderWiped())
    }

    @Test
    fun `no keys and an unreadable vault both read as version 0 without throwing`() {
        assertEquals("record keys: no keys must read as version 0", 0, port(MemoryVault(null, null, 0)).currentKeyVersion())
        val broken = vault(2).also { it.failReads = true }
        assertEquals("record keys: a vault that throws must read as version 0", 0, port(broken).currentKeyVersion())
    }

    @Test
    fun `seal gives the frame of the published framing vector one`() {
        val v = vault(1)
        val sealed = port(v).seal(clientA, body)
        assertNotNull("record keys: seal with keys at version 1 must give a record", sealed)
        assertEquals("record keys: the sealed record must carry key version 1", 1, sealed!!.keyVersion)
        assertEquals("record keys: the frame differs from framing vector one", vectorOneFrame, sealed.encrypted)
        assertTrue("record keys: seal must wipe the key holder", v.everyHolderWiped())
    }

    @Test
    fun `seal leaves the caller's body untouched and asks for exactly one nonce`() {
        val nonces = CountingNonces(nonceOne)
        val given = body
        port(vault(1), nonces).seal(clientA, given)
        assertArrayEquals("record keys: seal must not write the caller's body", body, given)
        assertEquals("record keys: seal must ask for exactly one nonce", 1, nonces.calls)
    }

    @Test
    fun `seal binds the stored key version into the associated data`() {
        val sealed = port(vault(2)).seal(clientA, body)!!
        assertEquals("record keys: the sealed record must carry key version 2", 2, sealed.keyVersion)
        val tag = Base64.getDecoder().decode(sealed.encrypted).takeLast(16).toByteArray()
        assertArrayEquals("record keys: the tag at version 2 differs from framing vector two", hex(v2Tag), tag)
    }

    @Test
    fun `seal refuses with null when there are no keys or the version is 0`() {
        assertNull("record keys: seal with no keys must be null", port(MemoryVault(null, null, 0)).seal(clientA, body))
        val zero = vault(0)
        assertNull("record keys: seal at version 0 must be null", port(zero).seal(clientA, body))
        assertTrue("record keys: a refused seal must still wipe the key holder", zero.everyHolderWiped())
        assertNull("record keys: seal with a vault that throws must be null", port(vault(1).also { it.failReads = true }).seal(clientA, body))
    }

    @Test
    fun `seal refuses a body over the cap and a client id that is not canonical`() {
        assertNull("record keys: a body over 524288 bytes must be null", port(vault(1)).seal(clientA, ByteArray(524289)))
        assertNull("record keys: an upper-case client id must be null", port(vault(1)).seal(clientA.uppercase(), body))
    }

    @Test
    fun `open gives back the body of framing vector one`() {
        val v = vault(1)
        val opened = port(v).open(clientA, 1, vectorOneFrame)
        assertArrayEquals("record keys: framing vector one did not open to the record body", body, opened)
        assertTrue("record keys: open must wipe the key holder", v.everyHolderWiped())
    }

    @Test
    fun `a sealed record opens again`() {
        val sealed = port(vault(4), CountingUpNonces(0x30)).seal(clientB, body)!!
        assertArrayEquals(
            "record keys: a record sealed at version 4 did not open again",
            body,
            port(vault(4)).open(clientB, 4, sealed.encrypted),
        )
    }

    @Test
    fun `open refuses the ADR-006 negatives with null`() {
        val p = port(vault(1))
        assertNull("record keys: a wrong client id must not open", p.open(clientB, 1, vectorOneFrame))
        assertNull("record keys: a flipped tag must not open", p.open(clientA, 1, flipLastByte(vectorOneFrame)))
        assertNull(
            "record keys: a 27-byte frame must not open",
            p.open(clientA, 1, "AAECAwQFBgcICQoLoKGio6SlpqeoqaqrrK2u"),
        )
        assertNull("record keys: text that is not base64 must not open", p.open(clientA, 1, "not base64!"))
        assertNull("record keys: an empty text must not open", p.open(clientA, 1, ""))
    }

    @Test
    fun `open refuses a key version other than the stored one`() {
        assertNull(
            "record keys: a row claiming version 2 must not open with the version 1 key",
            port(vault(1)).open(clientA, 2, vectorOneFrame),
        )
        assertNull(
            "record keys: a version 1 row must not open when the phone holds version 2 only",
            port(vault(2)).open(clientA, 1, vectorOneFrame),
        )
        assertNull("record keys: version 0 is never opened here", port(vault(1)).open(clientA, 0, vectorOneFrame))
    }

    @Test
    fun `open refuses with null when there are no keys`() {
        assertNull("record keys: open with no keys must be null", port(MemoryVault(null, null, 0)).open(clientA, 1, vectorOneFrame))
        assertNull(
            "record keys: open with a vault that throws must be null",
            port(vault(1).also { it.failReads = true }).open(clientA, 1, vectorOneFrame),
        )
    }
}
