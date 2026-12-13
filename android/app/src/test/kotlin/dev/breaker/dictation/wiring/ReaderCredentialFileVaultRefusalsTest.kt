package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import java.io.File
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Shared record and key fixtures for the refusal tests.
private const val READER_DEK_BYTE: Byte = 10
private const val READER_BOX_BYTE: Byte = 100

private const val READER_ONE_BYTES = 69

private const val READER_TWO_BYTES = 105

private fun readerKeys(): AccountKeys = AccountKeys(
    DataEncryptionKey(ByteArray(32) { READER_DEK_BYTE }),
    BoxPrivateKey(ByteArray(32) { READER_BOX_BYTE }),
)

/** A seal that counts its unseal calls and answers the same bytes whatever file it is given. */
internal class ReaderCountingSeal(private val answer: ByteArray) : SessionSeal {
    var calls: Int = 0
        private set

    override fun seal(plain: ByteArray): ByteArray = plain.copyOf()

    override fun unseal(sealed: ByteArray): ByteArray {
        calls = calls + 1
        return answer.copyOf()
    }
}

/** A seal whose unseal refuses every file. */
internal class ReaderRefusingSeal : SessionSeal {
    override fun seal(plain: ByteArray): ByteArray = plain.copyOf()
    override fun unseal(sealed: ByteArray): ByteArray = throw IllegalArgumentException("refused")
}

/** A seal whose unseal answers the same bytes whatever file it is given. */
internal class ReaderFixedAnswerSeal(private val answer: ByteArray) : SessionSeal {
    override fun seal(plain: ByteArray): ByteArray = plain.copyOf()
    override fun unseal(sealed: ByteArray): ByteArray = answer.copyOf()
}

/** The refusal rules of the reader path, in their own file so that
 * [ReaderCredentialFileVaultTest] stays under the 300 line cap. The three seals and the two record
 * fixtures these tests hand the vault are declared here once as internal, and the other file uses
 * the same declarations rather than a second copy of them.
 */
class ReaderCredentialFileVaultRefusalsTest {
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
    fun `a file over the size cap is not opened even when its content would open`() {
        val seal = ReaderFixedAnswerSeal(validOneRecord(1))
        vaultFile().writeBytes(ByteArray(65537) { 1 })
        assertNull("a file over 64 KiB reads as nothing", vault(seal).readKeys())
    }

    @Test
    fun `the same fixed answer opens when the file is small`() {
        // The file must be one of the two exact sealed sizes (98 or 134)
        // before the seal is called. 134 is SEALED_TWO, so the answer that matches it is the
        // FORMAT 2 record of 105 plain bytes. The assertion is unchanged: the same fixed answer
        // still opens.
        val seal = ReaderFixedAnswerSeal(validTwoRecord(1))
        vaultFile().writeBytes(ByteArray(134) { 1 })
        val back = vault(seal).readKeys()
        assertNotNull("the control must open", back)
        assertEquals("version of the fixed record", 1, back!!.keyVersion)
    }

    @Test
    fun `a file that is not one of the two exact sealed sizes never reaches the seal`() {
        // The exact sealed length is checked
        // before the seal is called, so a counting seal must never be invoked for 97, 99, 133
        // or 135 bytes.
        val one = ReaderCountingSeal(validOneRecord(1))
        for (size in intArrayOf(97, 99, 133, 135)) {
            vaultFile().writeBytes(ByteArray(size) { 1 })
            assertNull("a $size byte file must read as nothing", vault(one).readKeys())
        }
        assertEquals("the seal must never be called for an illegal size", 0, one.calls)
        vaultFile().writeBytes(ByteArray(98) { 1 })
        assertNotNull("a 98 byte file must open", vault(one).readKeys())
        assertEquals("the small legal size does reach the seal", 1, one.calls)
        val two = ReaderCountingSeal(validTwoRecord(1))
        vaultFile().writeBytes(ByteArray(134) { 1 })
        assertNotNull("a 134 byte file must open", vault(two).readKeys())
        assertEquals("the large legal size also reaches the seal", 1, two.calls)
    }

    @Test
    fun `a missing file reads as nothing`() {
        assertNull("no file, no keys", aesVault().readKeys())
    }

    @Test
    fun `a seal that refuses to open gives nothing and does not throw`() {
        // A write re-reads its record through the same reader path before
        // it renames, so a seal that cannot read back cannot complete a write. The setup therefore
        // uses the real seal and only the read uses the refusing one.
        aesVault().saveKeys(readerKeys(), 1)
        assertNull("a refusal must read as nothing", vault(ReaderRefusingSeal()).readKeys())
    }

    @Test
    fun `an opened record of the wrong length gives nothing`() {
        // A wrong length has two shapes now, one per format, so the fixture
        // is the sealed size of the format under test and the pin names that format.
        vaultFile().writeBytes(ByteArray(98) { 1 })
        assertNull("68 bytes is not a record", vault(ReaderFixedAnswerSeal(ByteArray(68))).readKeys())
        assertNull("70 bytes is not a record", vault(ReaderFixedAnswerSeal(ByteArray(70))).readKeys())
        assertNotNull(
            "69 bytes with the format byte is a record",
            vault(ReaderFixedAnswerSeal(validOneRecord(2))).readKeys(),
        )
        vaultFile().writeBytes(ByteArray(134) { 1 })
        assertNull("104 bytes is not a record", vault(ReaderFixedAnswerSeal(ByteArray(104))).readKeys())
        assertNull("106 bytes is not a record", vault(ReaderFixedAnswerSeal(ByteArray(106))).readKeys())
        assertNotNull(
            "105 bytes with the format byte is a record",
            vault(ReaderFixedAnswerSeal(validTwoRecord(1))).readKeys(),
        )
    }

    @Test
    fun `an opened record with another format byte or a negative version gives nothing`() {
        // The fixture is a legal sealed size so the fixed answer is
        // reached; the three assertions below keep their intent exactly.
        vaultFile().writeBytes(ByteArray(134) { 1 })
        // Each of the three is built from the FORMAT 2 body, so each is refused by the check it
        // names: 3 is neither format, the top version bit is a negative version, and the untouched
        // record is the control that must open.
        val otherFormat = validTwoRecord(1)
        otherFormat[0] = 3
        assertNull("format byte 3 is not this format", vault(ReaderFixedAnswerSeal(otherFormat)).readKeys())
        val negative = validTwoRecord(1)
        negative[1] = 0x80.toByte()
        assertNull("a negative version is refused", vault(ReaderFixedAnswerSeal(negative)).readKeys())
        assertNotNull("the untouched record opens", vault(ReaderFixedAnswerSeal(validTwoRecord(1))).readKeys())
    }
}
