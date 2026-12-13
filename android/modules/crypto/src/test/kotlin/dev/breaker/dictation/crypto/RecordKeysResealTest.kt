package dev.breaker.dictation.crypto

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves [RecordKeysImpl.reseal] and [RecordKeysImpl.convertSealed] with the real
 * [AccountKeyServiceImpl], real AES-256-GCM and the libsodium sealed-box vectors of [UnsealBoxData].
 *
 * A key version 0 record resealed at version 1 with nonce one must give the frame of framing vector one
 * (the python `cryptography` oracle of [CryptoServiceTestFixture]). A converted agent result is checked
 * against the platform cipher used directly (`jcaSeal`, which the fixture checks against the published
 * GCM test case 16), never against the code under test.
 */
class RecordKeysResealTest : CryptoServiceTestFixture() {
    private val boxKey = hex(UnsealBoxData.recipientPrivateKeyHex)

    private val vectorOneFrame =
        "kJGSk5SVlpeYmZqbYt3a6OeL3C/ynbJxP0YJH/KZkpAH+Vfuwh0H+9IffRzCXsReNwY/9vHI0SSCZpJ1xLHJJSVTx7DTxT0q" +
            "ClHuC+AokIrIyx4en5BuI0SU+P9l64cEYvylmdi3KPbxhdVaedgJzjv9NY8aElM420uoZ+6uA0LolDxOpCDhGhW50szI" +
            "lKSbEG6IukDlfLHFHoPLCg=="

    private fun vault(version: Int = 1, box: ByteArray = boxKey) = MemoryVault(dekBytes, box, version)

    private fun port(vault: MemoryVault, nonces: NonceSource = CountingNonces(nonceOne)) =
        RecordKeysImpl(AccountKeyServiceImpl(nonces, { size -> ByteArray(size) }, SealedBoxOpener()), vault)

    private val body get() = r1Text.toByteArray(Charsets.UTF_8)
    private val plain get() = Base64.getEncoder().encodeToString(body)

    private fun plainOf(text: String) = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    @Test
    fun `a version 0 record resealed at version 1 is framing vector one`() {
        val v = vault(1)
        val sealed = port(v).reseal(clientA, 0, plain)
        assertNotNull("record keys: a good version 0 record must reseal", sealed)
        assertEquals("record keys: the resealed record must carry version 1", 1, sealed!!.keyVersion)
        assertEquals("record keys: the resealed frame differs from framing vector one", vectorOneFrame, sealed.encrypted)
        assertTrue("record keys: reseal must wipe the key holder", v.everyHolderWiped())
    }

    @Test
    fun `a version 0 record that is not strict padded base64 is refused`() {
        val p = port(vault(1))
        // 130 bytes, so the padded base64 ends in "==" (the 129-byte record body needs no padding).
        val padded = plainOf(r1Text.replace("truck", "truck!"))
        assertTrue("record keys: the test body must end in padding", padded.endsWith("=="))
        assertNotNull("record keys: the padded form of the 130-byte body must reseal", p.reseal(clientA, 0, padded))
        assertNull("record keys: unpadded base64 must not reseal", p.reseal(clientA, 0, padded.trimEnd('=')))
        // "truck?>" makes the base64 hold a '/', so the url-safe form really differs.
        val slashed = plainOf(r1Text.replace("truck", "truck?>"))
        assertTrue("record keys: the test body must hold a slash", '/' in slashed)
        assertNotNull("record keys: the standard form of that body must reseal", p.reseal(clientA, 0, slashed))
        assertNull("record keys: url-safe base64 must not reseal", p.reseal(clientA, 0, slashed.replace('/', '_')))
        assertNull("record keys: a line break inside must not reseal", p.reseal(clientA, 0, plain.substring(0, 8) + "\n" + plain.substring(8)))
        assertNull("record keys: an empty text must not reseal", p.reseal(clientA, 0, ""))
    }

    @Test
    fun `a version 0 record whose body the codec refuses is refused`() {
        val p = port(vault(1))
        assertNull("record keys: body version 2 must not reseal", p.reseal(clientA, 0, plainOf(r1Text.replace("\"v\":1", "\"v\":2"))))
        assertNull("record keys: an unknown key must not reseal", p.reseal(clientA, 0, plainOf(r1Text.replace("\"model\"", "\"modal\""))))
        assertNull("record keys: text that is not JSON must not reseal", p.reseal(clientA, 0, plainOf("hello")))
        assertNull("record keys: a body over 524288 bytes must not reseal", p.reseal(clientA, 0, Base64.getEncoder().encodeToString(ByteArray(524289))))
    }

    @Test
    fun `a record at the current version is resealed under a fresh nonce`() {
        val nonces = CountingNonces(nonceTwo)
        val sealed = port(vault(1), nonces).reseal(clientA, 1, vectorOneFrame)
        assertNotNull("record keys: a record at the current version must reseal", sealed)
        assertNotEquals("record keys: reseal must use a fresh nonce", vectorOneFrame, sealed!!.encrypted)
        assertEquals("record keys: reseal must ask for exactly one nonce", 1, nonces.calls)
        assertArrayEquals(
            "record keys: the resealed record did not open to the same body",
            body,
            port(vault(1)).open(clientA, 1, sealed.encrypted),
        )
    }

    @Test
    fun `a record at an older version is refused because no older key is held`() {
        assertNull("record keys: a version 1 record must not reseal on a version 2 phone", port(vault(2)).reseal(clientA, 1, vectorOneFrame))
        assertNull("record keys: a version above the current one must not reseal", port(vault(1)).reseal(clientA, 2, vectorOneFrame))
        assertNull("record keys: a negative version must not reseal", port(vault(1)).reseal(clientA, -1, plain))
    }

    @Test
    fun `reseal refuses a damaged frame, no keys and version 0 keys`() {
        val damaged = Base64.getDecoder().decode(vectorOneFrame).also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertNull("record keys: a damaged frame must not reseal", port(vault(1)).reseal(clientA, 1, Base64.getEncoder().encodeToString(damaged)))
        assertNull("record keys: reseal with no keys must be null", port(MemoryVault(null, null, 0)).reseal(clientA, 0, plain))
        assertNull("record keys: reseal at a phone version 0 must be null", port(vault(0)).reseal(clientA, 0, plain))
        assertNull("record keys: reseal with a vault that throws must be null", port(vault(1).also { it.failReads = true }).reseal(clientA, 0, plain))
    }

    @Test
    fun `an agent result sealed to the box key converts to a record at the current version`() {
        val v = vault(1)
        val box = hex(UnsealBoxData.validBoxHex)
        val given = box.copyOf()
        val sealed = port(v).convertSealed(clientA, given)
        assertNotNull("record keys: a valid sealed agent result must convert", sealed)
        assertEquals("record keys: the converted record must carry version 1", 1, sealed!!.keyVersion)
        val expected = nonceOne + jcaSeal(dekBytes, nonceOne, aadFor(clientA, 1), hex(UnsealBoxData.validPlainHex))
        assertEquals(
            "record keys: the converted frame differs from the platform cipher's frame",
            Base64.getEncoder().encodeToString(expected),
            sealed.encrypted,
        )
        assertArrayEquals("record keys: convertSealed must not write the caller's box", box, given)
        assertTrue("record keys: convertSealed must wipe the key holder", v.everyHolderWiped())
    }

    @Test
    fun `convertSealed refuses a bad box, a local body, the wrong key and no keys`() {
        val good = hex(UnsealBoxData.validBoxHex)
        assertNull("record keys: a local-source body must not convert", port(vault(1)).convertSealed(clientA, hex(UnsealBoxData.localBoxHex)))
        assertNull("record keys: an out-of-order body must not convert", port(vault(1)).convertSealed(clientA, hex(UnsealBoxData.orderBoxHex)))
        assertNull("record keys: an empty array must not convert", port(vault(1)).convertSealed(clientA, ByteArray(0)))
        assertNull(
            "record keys: a box for another key must not convert",
            port(vault(1, hex(UnsealBoxData.wrongRecipientPrivateKeyHex))).convertSealed(clientA, good),
        )
        assertNull("record keys: convertSealed with no keys must be null", port(MemoryVault(null, null, 0)).convertSealed(clientA, good))
        assertNull("record keys: convertSealed at phone version 0 must be null", port(vault(0)).convertSealed(clientA, good))
        assertNull("record keys: a non-canonical client id must not convert", port(vault(1)).convertSealed("not-a-uuid", good))
    }
}
