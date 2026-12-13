package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import java.io.File
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The previous-key slot rules of the vault, in their own file so that [CredentialFileVaultTest]
 * stays under the 500 line cap. The fixtures these tests use are declared here too: a test file
 * may not see another's private members, and these six are about the previous key nothing else.
 */
class CredentialFileVaultPreviousKeyTest {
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
     * A plain FORMAT 2 record of 105 bytes: the format byte, four version bytes, the data key,
     * the box key, then the previous key slot. The keys are filler and [previousDek] is the slot.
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

    private fun CredentialFileVault.save(version: Int) = saveKeys(keysOf(), version)

    @Test
    fun `a record written with no previous key reads back with no previous key`() {
        // An empty previous slot is version 0 and 32 zero bytes, and it
        // reads back as absence, never a 32 zero byte key.
        vault().save(4)
        val back = vault().readKeys() ?: throw AssertionError("the record must read back")
        assertEquals("the current version must come back", 4, back.keyVersion)
        assertNull("an empty previous slot holds no key", back.previousDek)
        assertNull("an empty previous slot holds no version", back.previousKeyVersion)
        assertFalse("no previous key is held", back.hasPreviousDek)
    }

    @Test
    fun `a set previous key survives a keep save byte for byte`() {
        // Set stores the previous key, and the default Keep carries the
        // stored previous key over unchanged.
        val previousDek = ByteArray(32) { 3 }
        vault().saveKeys(keysOf(), 5, PreviousKeySlot.Set(3, previousDek))
        val set = vault().readKeys() ?: throw AssertionError("the record must read back")
        assertEquals("the previous version must come back", 3, set.previousKeyVersion)
        assertArrayEquals(
            "the previous key must come back byte for byte",
            previousDek,
            set.previousDek!!.bytes,
        )
        set.wipe()
        val next = AccountKeys(
            DataEncryptionKey(ByteArray(32) { 44 }),
            BoxPrivateKey(ByteArray(32) { 55 }),
        )
        vault().saveKeys(next, 6)
        val kept = vault().readKeys() ?: throw AssertionError("the record must read back")
        assertArrayEquals(
            "the new current key must be stored",
            ByteArray(32) { 44 },
            kept.keys.dek.bytes,
        )
        assertEquals("the previous version must survive a keep", 3, kept.previousKeyVersion)
        assertArrayEquals(
            "the previous key must survive a keep unchanged",
            previousDek,
            kept.previousDek!!.bytes,
        )
        kept.wipe()
        next.wipe()
    }

    @Test
    fun `a dropped previous key leaves no previous key stored`() {
        // Drop removes the slot, and it reads back as absence.
        vault().saveKeys(keysOf(), 5, PreviousKeySlot.Set(3, ByteArray(32) { 3 }))
        assertNotNull("the previous key is stored", vault().readKeys()!!.previousDek)
        vault().saveKeys(keysOf(), 6, PreviousKeySlot.Drop)
        val back = vault().readKeys() ?: throw AssertionError("the record must read back")
        assertNull("a dropped previous key is gone", back.previousDek)
        assertNull("a dropped previous key carries no version", back.previousKeyVersion)
    }

    @Test
    fun `a two argument save keeps the stored previous key`() {
        // The port defaults to Keep, so a two argument save keeps
        // whatever previous key is already stored.
        vault().saveKeys(keysOf(), 5, PreviousKeySlot.Set(2, ByteArray(32) { 3 }))
        vault().saveKeys(keysOf(), 6)
        val back = vault().readKeys() ?: throw AssertionError("the record must read back")
        assertEquals("the two argument save must keep the previous key", 2, back.previousKeyVersion)
        assertArrayEquals(ByteArray(32) { 3 }, back.previousDek!!.bytes)
    }

    @Test
    fun `a previous version that is not below the current version is refused`() {
        // The stored previous version must be below the current one,
        // refused, never coerced. The write path refuses through its own read back.
        assertThrows(VaultWriteFailedException::class.java) {
            vault().saveKeys(keysOf(), 5, PreviousKeySlot.Set(5, ByteArray(32) { 3 }))
        }
        assertNull("nothing may be stored", vault().readKeys())
    }

    @Test
    fun `a hand built record with a previous version at the current version is refused`() {
        // At the reader: a previous version at or above the current one
        // is refused, so a record that claims it is not a record.
        val at = plainRecordTwo(4, 4, ByteArray(32) { 3 })
        file().writeBytes(seal.seal(at))
        assertNull("a previous version at the current one must read as nothing", vault().readKeys())
        val above = plainRecordTwo(4, 5, ByteArray(32) { 3 })
        file().writeBytes(seal.seal(above))
        assertNull("a previous version above the current one must read as nothing", vault().readKeys())
        val below = plainRecordTwo(4, 3, ByteArray(32) { 3 })
        file().writeBytes(seal.seal(below))
        assertNotNull("a previous version below the current one is a record", vault().readKeys())
    }
}
