package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import java.io.File
import java.io.IOException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val READER_DEK_BYTE: Byte = 10
private const val READER_BOX_BYTE: Byte = 100

// The seal overhead the real seal adds: one format byte of its own, 12 IV bytes and a 16 GCM tag.
// A pass-through fake carries it, so a file it writes is one of the two exact sealed sizes.
private const val READER_SEAL_OVERHEAD = 29

// The plain record of the card: 1 format byte, 4 version bytes (big-endian), 32 data key bytes,
// 32 box key bytes, then the previous key slot: 4 bytes of previous key version and 32 bytes of
// previous data key. 1 + 4 + 32 + 32 + 4 + 32 = 105 plain bytes, 134 sealed.
// The vault writes FORMAT 2 always; a FORMAT 1 record is 69 plain bytes
// and is read, never written.
private const val READER_ONE_BYTES = 69

private const val READER_TWO_BYTES = 105

private fun readerKeys(): AccountKeys = AccountKeys(
    DataEncryptionKey(ByteArray(32) { READER_DEK_BYTE }),
    BoxPrivateKey(ByteArray(32) { READER_BOX_BYTE }),
)

/**
 * Keeps the array the vault handed over (a reference) and a copy taken at that moment. It carries
 * the 29 bytes of seal overhead the real seal adds, so the file it writes is one of the two exact
 * sealed sizes the reader accepts and a write verifies through the reader path.
 */
private class ReaderCapturingSeal : SessionSeal {
    var reference: ByteArray? = null
    var copyAtSealTime: ByteArray? = null

    override fun seal(plain: ByteArray): ByteArray {
        reference = plain
        copyAtSealTime = plain.copyOf()
        return ByteArray(READER_SEAL_OVERHEAD) { OVERHEAD_BYTE } + plain
    }

    override fun unseal(sealed: ByteArray): ByteArray =
        sealed.copyOfRange(READER_SEAL_OVERHEAD, sealed.size)

    private companion object {
        const val OVERHEAD_BYTE: Byte = 9
    }
}

/** A seal that cannot seal: the vault must write nothing. */
private class ReaderBrokenSeal : SessionSeal {
    override fun seal(plain: ByteArray): ByteArray = throw IllegalStateException("cannot seal")
    override fun unseal(sealed: ByteArray): ByteArray = throw IllegalStateException("cannot unseal")
}

/** Tests of CredentialFileVault written from its KDoc, the card and the 32 byte keys of ADR-006. */
class ReaderCredentialFileVaultTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val aesKey: SecretKey = SecretKeySpec(ByteArray(32) { 5 }, "AES")

    // Read on use: the folder rule creates the folder after this object is built.
    private fun vaultFile(): File = File(tmp.root, "credentials.vault")

    private fun vault(seal: SessionSeal): CredentialFileVault = CredentialFileVault(vaultFile(), seal)

    private fun aesVault(): CredentialFileVault =
        vault(AesSessionSeal(CREDENTIAL_VAULT_PURPOSE) { aesKey })

    /**
     * The FORMAT 1 record of the card: the format byte 1, four big-endian version bytes, the data
     * key and the box key - 69 plain bytes, with no previous key slot in it.
     */
    private fun validOneRecord(version: Int): ByteArray {
        val record = ByteArray(READER_ONE_BYTES)
        record[0] = 1
        record[1] = (version ushr 24).toByte()
        record[2] = (version ushr 16).toByte()
        record[3] = (version ushr 8).toByte()
        record[4] = version.toByte()
        for (i in 0 until 32) {
            record[5 + i] = READER_DEK_BYTE
            record[37 + i] = READER_BOX_BYTE
        }
        return record
    }

    /**
     * The FORMAT 2 record the vault writes: [validOneRecord] with its format byte set to 2, then
     * the previous key slot - four bytes of previous key version and 32 zeros - to 105 bytes.
     */
    private fun validTwoRecord(version: Int): ByteArray {
        val record = validOneRecord(version)
        record[0] = 2
        return record + ByteArray(READER_TWO_BYTES - READER_ONE_BYTES)
    }

    @Test
    fun `a record holds the data key then the box key after five header bytes`() {
        // The record is 105 bytes and closes with the previous key slot;
        // the data key at 5..36 and the box key at 37..68 are unchanged.
        val seal = ReaderCapturingSeal()
        vault(seal).saveKeys(readerKeys(), 0)
        val plain = seal.copyAtSealTime ?: throw AssertionError("the seal never got a record")
        assertEquals("the plain record is 105 bytes long", READER_TWO_BYTES, plain.size)
        assertEquals("first data key byte", READER_DEK_BYTE, plain[5])
        assertEquals("last data key byte", READER_DEK_BYTE, plain[36])
        assertEquals("first box key byte", READER_BOX_BYTE, plain[37])
        assertEquals("last box key byte", READER_BOX_BYTE, plain[68])
        assertArrayEquals(
            "an empty previous slot is key version 0",
            byteArrayOf(0, 0, 0, 0),
            plain.copyOfRange(69, 73),
        )
        assertArrayEquals(
            "an empty previous slot is 32 zero bytes",
            ByteArray(32),
            plain.copyOfRange(73, 105),
        )
        val back = vault(seal).readKeys() ?: throw AssertionError("the record must read back")
        assertNull(
            "an empty previous slot reads as absent, never a zero key",
            back.previousDek,
        )
        assertNull("an empty previous slot carries no version", back.previousKeyVersion)
    }

    @Test
    fun `the key version is written as four big endian bytes after the format byte`() {
        val seal = ReaderCapturingSeal()
        vault(seal).saveKeys(readerKeys(), 0x01020304)
        val plain = seal.copyAtSealTime ?: throw AssertionError("the seal never got a record")
        assertArrayEquals(
            "bytes one to four are the version, most significant first",
            byteArrayOf(1, 2, 3, 4),
            plain.copyOfRange(1, 5),
        )
    }

    @Test
    fun `the array handed to the seal is all zero once the save returns`() {
        val seal = ReaderCapturingSeal()
        vault(seal).saveKeys(readerKeys(), 3)
        val handed = seal.reference ?: throw AssertionError("the seal never got a record")
        assertTrue("the vault must zero its plain record", handed.all { it == 0.toByte() })
        val copy = seal.copyAtSealTime ?: throw AssertionError("no copy")
        assertTrue("the record was not empty when it was sealed", copy.any { it != 0.toByte() })
    }

    @Test
    fun `a seal that fails leaves the old value in place`() {
        aesVault().saveKeys(readerKeys(), 7)
        assertThrows(IllegalStateException::class.java) {
            vault(ReaderBrokenSeal()).saveKeys(readerKeys(), 8)
        }
        val back = aesVault().readKeys()
        assertNotNull("the old record must still read", back)
        assertEquals("the old version must stay", 7, back!!.keyVersion)
    }

    @Test
    fun `a move that fails leaves no temporary file behind`() {
        // A non-empty folder stands where the vault file belongs, so the final move must fail
        // after the temporary file was written.
        val blocker = vaultFile()
        assertTrue(blocker.mkdirs())
        File(blocker, "inner").writeBytes(byteArrayOf(1))
        assertThrows(IOException::class.java) {
            vault(ReaderCapturingSeal()).saveKeys(readerKeys(), 1)
        }
        assertFalse(
            "no temporary file may stay",
            File(tmp.root, "credentials.vault.tmp").exists(),
        )
    }

    @Test
    fun `a file cut short by one byte reads as nothing and the whole file reads`() {
        aesVault().saveKeys(readerKeys(), 1)
        val whole = vaultFile().readBytes()
        assertNotNull("the untouched file reads", aesVault().readKeys())
        vaultFile().writeBytes(whole.copyOf(whole.size - 1))
        assertNull("a file one byte short must not open", aesVault().readKeys())
    }

    @Test
    fun `each read gives a new holder and wiping one leaves the other whole`() {
        aesVault().saveKeys(readerKeys(), 1)
        val first = aesVault().readKeys()!!
        val second = aesVault().readKeys()!!
        assertNotSame("two reads must not share a holder", first, second)
        first.wipe()
        assertArrayEquals(
            "the second holder keeps its data key",
            ByteArray(32) { READER_DEK_BYTE },
            second.keys.dek.bytes,
        )
    }

    @Test
    fun `wipeAll removes the file and the keys read as nothing afterwards`() {
        aesVault().saveKeys(readerKeys(), 1)
        assertTrue("the save wrote the file", vaultFile().isFile)
        aesVault().wipeAll()
        assertFalse("the file is gone", vaultFile().exists())
        assertNull("nothing to read", aesVault().readKeys())
    }

    @Test
    fun `the credentials file of the wiring is called credentials vault in the files folder`() {
        val file = credentialsFile(tmp.root)
        assertEquals("credentials.vault", file.name)
        assertEquals(tmp.root, file.parentFile)
    }
}
