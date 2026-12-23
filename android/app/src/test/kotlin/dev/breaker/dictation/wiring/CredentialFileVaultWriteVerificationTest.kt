package dev.breaker.dictation.wiring

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import java.io.File
import java.io.IOException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** The write path's own verification: a write is checked against what the reader can read back. */
class CredentialFileVaultWriteVerificationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key: SecretKey = SecretKeySpec(ByteArray(32) { 5 }, "AES")
    private val seal = AesSessionSeal(CREDENTIAL_VAULT_PURPOSE) { key }

    private fun file(): File = File(tmp.root, "credentials.vault")

    private fun vault(): CredentialFileVault = CredentialFileVault(file(), seal)

    private fun keysOf(): AccountKeys = AccountKeys(
        DataEncryptionKey(ByteArray(32) { (it + 10).toByte() }),
        BoxPrivateKey(ByteArray(32) { (it + 100).toByte() }),
    )

    /**
     * A seal that seals legally and lies when it opens: it returns the plain record it was handed
     * with one byte flipped in the DEK, clear of the format and version bytes, so
     * the record that comes back has the legal shape and the wrong key. The vault's own comparison is
     * the only thing that can notice, which is the point of the stub.
     */
    private class LyingSeal : SessionSeal {
        override fun seal(plain: ByteArray): ByteArray =
            ByteArray(SEAL_OVERHEAD_BYTES) { OVERHEAD_BYTE } + plain

        override fun unseal(sealed: ByteArray): ByteArray {
            val plain = sealed.copyOfRange(SEAL_OVERHEAD_BYTES, sealed.size)
            plain[DEK_START] = (plain[DEK_START].toInt() xor 1).toByte()
            return plain
        }

        private companion object {
            const val OVERHEAD_BYTE: Byte = 9
        }
    }

    @Test
    fun `a record the reader opens with a different key is refused and the good record stays`() {
        // save() re-reads what it wrote through the reader and compares it with what it was asked to
        // store, and only a record that agrees is renamed over the target. This test fails the moment
        // that comparison stops working, which no other test in this suite can notice.
        vault().saveKeys(keysOf(), 4)
        val good: ByteArray = file().readBytes()
        val lying = CredentialFileVault(file(), LyingSeal())

        assertThrows(VaultWriteFailedException::class.java) { lying.saveKeys(keysOf(), 5) }

        assertArrayEquals("the stored record is untouched by a refused write", good, file().readBytes())
        assertFalse(
            "a refused write leaves no temporary file",
            File(tmp.root, file().name + ".tmp").exists(),
        )
    }

    @Test
    fun `a temporary file that cannot be deleted fails the wipe and the record goes all the same`() {
        vault().saveKeys(keysOf(), 4)
        assertTrue(File(tmp.root, "credentials.vault.tmp/child").mkdirs())

        assertThrows(IOException::class.java) { vault().wipeAll() }

        assertFalse("the keys stay beside a temporary file that cannot be deleted", file().exists())
    }

    @Test
    fun `a wipe deletes a temporary file that stands alone`() {
        val temp = File(tmp.root, "credentials.vault.tmp")
        temp.writeBytes(byteArrayOf(1))

        vault().wipeAll()

        assertFalse("the temporary file stays when no record is stored", temp.exists())
    }
}
