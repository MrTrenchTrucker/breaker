package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import java.io.File
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** The caller-integrity half of the vault: what a save leaves untouched in the hands it was
 * given, in its own file so that [CredentialFileVaultTest] stays under the 300 line cap. The
 * fixtures these tests use are declared here too, because one test file cannot see another's
 * private members.
 */
class CredentialFileVaultIntegrityTest {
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
    fun `a save leaves the callers keys and the callers previous key bytes intact`() {
        // Pinned. The vault stores copies, so wiping what a save was handed is
        // wiping the caller's keys: after a Set save and after a Keep save the caller's arrays and
        // the previous key bytes it passed are unchanged, and only what the vault copied is wiped.
        val keys = keysOf()
        val previousDek = ByteArray(32) { 3 }
        vault().saveKeys(keys, 5, PreviousKeySlot.Set(3, previousDek))
        assertArrayEquals("the callers data key survives a set save", dekBytes(), keys.dek.bytes)
        assertArrayEquals(
            "the callers box key survives a set save",
            boxBytes(),
            keys.boxPrivateKey.copyBytes(),
        )
        assertArrayEquals(
            "the previous key bytes handed over survive the save",
            ByteArray(32) { 3 },
            previousDek,
        )
        vault().saveKeys(keys, 6)
        assertArrayEquals("the callers data key survives a keep save", dekBytes(), keys.dek.bytes)
        assertArrayEquals(
            "the callers box key survives a keep save",
            boxBytes(),
            keys.boxPrivateKey.copyBytes(),
        )
        val stored = vault().readKeys()!!
        assertArrayEquals("the stored copy carries the previous key", ByteArray(32) { 3 }, stored.previousDek!!.bytes)
        keys.wipe()
        val after = vault().readKeys()!!
        assertArrayEquals("the stored copy survives the caller wiping its own keys", dekBytes(), after.keys.dek.bytes)
        assertArrayEquals(
            "the stored previous key survives the caller wiping",
            ByteArray(32) { 3 },
            after.previousDek!!.bytes,
        )
        after.wipe()
        assertTrue("a wiped holder holds zeros", after.keys.dek.bytes.all { it == 0.toByte() })
    }

    @Test
    fun `the pinned caller integrity half the vault can be seen to honour`() {
        // The second half of the pinned caller-integrity item.
        // What is observable from outside the vault is pinned here: the caller's keys and the
        // previous bytes it handed over survive the save untouched, the stored previous key is the
        // record's alone, a read hands out a holder the caller may wipe to zeros, and wipeAll
        // removes the record. The vault's own copies are locals zeroed in the finally block of
        // saveKeys - source-verified, since a private local cannot be observed from a test.
        val keys = keysOf()
        val previousDek = ByteArray(32) { 3 }
        vault().saveKeys(keys, 5, PreviousKeySlot.Set(3, previousDek))
        assertArrayEquals("the callers data key survives", dekBytes(), keys.dek.bytes)
        assertArrayEquals("the callers box key survives", boxBytes(), keys.boxPrivateKey.copyBytes())
        assertArrayEquals("the handed over previous bytes survive", ByteArray(32) { 3 }, previousDek)
        val stored = vault().readKeys()!!
        assertArrayEquals("the stored previous key", ByteArray(32) { 3 }, stored.previousDek!!.bytes)
        stored.wipe()
        assertTrue(
            "a wiped holder holds zeros",
            stored.keys.dek.bytes.all { it == 0.toByte() } && stored.previousDek!!.bytes.all { it == 0.toByte() },
        )
        vault().wipeAll()
        assertNull("a wiped vault holds nothing", vault().readKeys())
    }

    @Test
    fun `wiping the callers keys after a save does not change what is stored`() {
        val keys = keysOf()
        vault().saveKeys(keys, 3)
        keys.wipe()
        assertArrayEquals(
            "wiring: the stored data key must be a copy",
            dekBytes(),
            vault().readKeys()!!.keys.dek.bytes,
        )
    }
}
