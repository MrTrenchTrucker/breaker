package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import java.io.File
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse

/** The vault's refusals: a record that does not open, is not one of the two exact shapes, or
 * is not a legal key gives nothing, in its own file so that [CredentialFileVaultTest] stays under
 * the 300 line cap. The fixtures these tests use are declared here too, because one test file
 * cannot see another's private members.
 */
class CredentialFileVaultReadFailureTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key: SecretKey = SecretKeySpec(ByteArray(32) { 5 }, "AES")
    private val seal = AesSessionSeal(CREDENTIAL_VAULT_PURPOSE) { key }

    private fun file(): File = File(tmp.root, "credentials.vault")

    private fun vault(): CredentialFileVault = CredentialFileVault(file(), seal)

    private fun CredentialFileVault.save(version: Int) = saveKeys(keysOf(), version)

    private fun keysOf(): AccountKeys = AccountKeys(
        DataEncryptionKey(ByteArray(32) { (it + 10).toByte() }),
        BoxPrivateKey(ByteArray(32) { (it + 100).toByte() }),
    )

    private fun dekBytes(): ByteArray = ByteArray(32) { (it + 10).toByte() }

    private fun boxBytes(): ByteArray = ByteArray(32) { (it + 100).toByte() }

    /** A plain record of [total] bytes: the format byte, four version bytes, then filler. */
    private fun plainRecord(format: Int, version: ByteArray, total: Int): ByteArray {
        val plain = ByteArray(total)
        plain[0] = format.toByte()
        for (i in version.indices) plain[1 + i] = version[i]
        for (i in 5 until total) plain[i] = 7
        return plain
    }

    /**
     * A plain FORMAT 2 record of 105 bytes: the format byte, four version bytes, the data key, the
     * box key, then the previous key slot. The keys are filler and [previousDek] is the slot.
     */
    private fun plainRecordTwo(version: Int, previousVersion: Int, previousDek: ByteArray): ByteArray {
        val plain = ByteArray(105)
        plain[0] = 2
        plain[1] = (version ushr 24).toByte()
        plain[2] = (version ushr 16).toByte()
        plain[3] = (version ushr 8).toByte()
        plain[4] = version.toByte()
        for (i in 0 until 32) plain[5 + i] = 7
        for (i in 0 until 32) plain[37 + i] = 7
        plain[69] = (previousVersion ushr 24).toByte()
        plain[70] = (previousVersion ushr 16).toByte()
        plain[71] = (previousVersion ushr 8).toByte()
        plain[72] = previousVersion.toByte()
        System.arraycopy(previousDek, 0, plain, 73, 32)
        return plain
    }
    @Test
    fun `a tampered file reads as nothing`() {
        vault().save(1)
        val bytes = file().readBytes()
        bytes[20] = (bytes[20].toInt() xor 1).toByte()
        file().writeBytes(bytes)
        assertNull("wiring: a changed byte must read as nothing", vault().readKeys())
    }

    @Test
    fun `a truncated file reads as nothing`() {
        vault().save(1)
        val bytes = file().readBytes()
        file().writeBytes(bytes.copyOfRange(0, bytes.size - 5))
        assertNull("wiring: a cut file must read as nothing", vault().readKeys())
    }

    @Test
    fun `a hand built record of the exact shape opens`() {
        file().writeBytes(seal.seal(plainRecord(1, byteArrayOf(0, 0, 0, 4), 69)))
        assertEquals("wiring: the control record must open", 4, vault().readKeys()!!.keyVersion)
    }

    @Test
    fun `a sealed record that is one byte short reads as nothing`() {
        file().writeBytes(seal.seal(plainRecord(1, byteArrayOf(0, 0, 0, 4), 68)))
        assertNull("wiring: a short plain record must read as nothing", vault().readKeys())
    }

    @Test
    fun `a sealed record that is one byte too long reads as nothing`() {
        file().writeBytes(seal.seal(plainRecord(1, byteArrayOf(0, 0, 0, 4), 70)))
        assertNull("wiring: a long plain record must read as nothing", vault().readKeys())
    }

    @Test
    fun `a sealed record with another format byte reads as nothing`() {
        // 2 was the byte this module refused; it is now the byte it
        // writes, so the byte that is genuinely another format is 3.
        file().writeBytes(seal.seal(plainRecord(3, byteArrayOf(0, 0, 0, 4), 69)))
        assertNull("wiring: another format byte must read as nothing", vault().readKeys())
    }

    @Test
    fun `a sealed record with a negative version reads as nothing`() {
        val minusOne = byteArrayOf(-1, -1, -1, -1)
        file().writeBytes(seal.seal(plainRecord(1, minusOne, 69)))
        assertNull("wiring: a negative version must read as nothing", vault().readKeys())
    }

    @Test
    fun `a file over the size cap reads as nothing`() {
        file().writeBytes(ByteArray(65537) { 1 })
        assertNull("wiring: a file over the cap must read as nothing", vault().readKeys())
    }

    @Test
    fun `a data key that is not 32 bytes is refused and nothing is written`() {
        val short = AccountKeys(DataEncryptionKey(ByteArray(31) { 1 }), BoxPrivateKey(boxBytes()))
        assertThrows(IllegalArgumentException::class.java) { vault().saveKeys(short, 1) }
        assertFalse("wiring: a refused save must write no file", file().exists())
    }

    @Test
    fun `a negative version is refused and nothing is written`() {
        assertThrows(IllegalArgumentException::class.java) { vault().saveKeys(keysOf(), -1) }
        assertFalse("wiring: a refused save must write no file", file().exists())
    }

}
