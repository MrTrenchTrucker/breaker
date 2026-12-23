package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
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

/**
 * A seal that carries the plain bytes as they are, with the 29 bytes of overhead the real seal adds,
 * so a file it writes is one of the two exact sealed sizes and a write verifies through the reader
 * path. The control that shows the file search can find a key.
 */
private class CfvIdentitySeal : SessionSeal {
    override fun seal(plain: ByteArray): ByteArray =
        ByteArray(OVERHEAD_BYTES) { OVERHEAD_BYTE } + plain

    override fun unseal(sealed: ByteArray): ByteArray =
        sealed.copyOfRange(OVERHEAD_BYTES, sealed.size)

    private companion object {
        const val OVERHEAD_BYTES: Int = 29
        const val OVERHEAD_BYTE: Byte = 9
    }
}

/**
 * A seal that carries the plain bytes as they are with the 29 bytes of overhead the real seal adds,
 * and opens its first record and refuses every one after. The write path reads a record twice -
 * once from the temporary file before the rename, once from the target after it - so this is the
 * stub for the second read failing, which no save could otherwise survive.
 */
private class CfvOnceSeal : SessionSeal {
    var reads: Int = 0
        private set

    override fun seal(plain: ByteArray): ByteArray =
        ByteArray(OVERHEAD_BYTES) { OVERHEAD_BYTE } + plain

    override fun unseal(sealed: ByteArray): ByteArray {
        reads = reads + 1
        if (reads > 1) throw IllegalStateException("the record will not open a second time")
        return sealed.copyOfRange(OVERHEAD_BYTES, sealed.size)
    }

    private companion object {
        const val OVERHEAD_BYTES: Int = 29
        const val OVERHEAD_BYTE: Byte = 9
    }
}

/** A seal that always fails to seal, to show a failed save leaves the old value and no temporary file. */
private class CfvFailingSeal : SessionSeal {
    override fun seal(plain: ByteArray): ByteArray = throw IllegalStateException("seal failed")
    override fun unseal(sealed: ByteArray): ByteArray = throw IllegalStateException("not used")
}

/** The credentials file vault over a real file and a real AES seal with its own label. */
class CredentialFileVaultTest {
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

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        for (start in 0..haystack.size - needle.size) {
            var same = true
            for (j in needle.indices) if (haystack[start + j] != needle[j]) same = false
            if (same) return true
        }
        return false
    }

    @Test
    fun `a saved version zero comes back with both keys`() {
        vault().save(0)
        val read = vault().readKeys()
        assertNotNull("wiring: saved keys must be read back", read)
        assertEquals("wiring: the version must come back", 0, read!!.keyVersion)
        assertArrayEquals("wiring: the data key must come back", dekBytes(), read.keys.dek.bytes)
        assertArrayEquals(
            "wiring: the box key must come back",
            boxBytes(),
            read.keys.boxPrivateKey.copyBytes(),
        )
    }

    private fun CredentialFileVault.save(version: Int) = saveKeys(keysOf(), version)

    @Test
    fun `the largest version comes back`() {
        vault().save(Int.MAX_VALUE)
        assertEquals(
            "wiring: the largest version must come back",
            Int.MAX_VALUE,
            vault().readKeys()!!.keyVersion,
        )
    }

    @Test
    fun `the plain record is the format byte then the big endian version then the two keys`() {
        // The vault writes FORMAT 2 always; the record is 105 bytes and
        // closes with the previous key slot, version 0 and zeros when nothing is stored.
        val seen = CfvIdentitySeal()
        CredentialFileVault(file(), seen).save(258)
        val bytes = seen.unseal(file().readBytes())
        assertEquals("wiring: the plain record must be 105 bytes", 105, bytes.size)
        assertEquals("wiring: the format byte must be 2", 2, bytes[0].toInt())
        assertArrayEquals(
            "wiring: the version must be big endian",
            byteArrayOf(0, 0, 1, 2),
            bytes.copyOfRange(1, 5),
        )
        assertArrayEquals("wiring: the data key must follow", dekBytes(), bytes.copyOfRange(5, 37))
        assertArrayEquals("wiring: the box key must close the keys", boxBytes(), bytes.copyOfRange(37, 69))
        assertArrayEquals(
            "wiring: an empty previous slot is key version 0",
            byteArrayOf(0, 0, 0, 0),
            bytes.copyOfRange(69, 73),
        )
        assertArrayEquals(
            "wiring: an empty previous slot is 32 zero bytes",
            ByteArray(32),
            bytes.copyOfRange(73, 105),
        )
    }

    @Test
    fun `a real format one record still opens with the same keys`() {
        // A pre-upgrade record (69 plain bytes, 98 sealed) is read, never
        // refused, and its data key and box key come back byte for byte.
        file().writeBytes(seal.seal(plainRecord(1, byteArrayOf(0, 0, 0, 4), 69)))
        val back = vault().readKeys()
        assertNotNull("a format one record must still open", back)
        assertEquals("the version must come back", 4, back!!.keyVersion)
        assertArrayEquals(
            "the data key must come back byte for byte",
            ByteArray(32) { 7 },
            back.keys.dek.bytes,
        )
        assertArrayEquals(
            "the box key must come back byte for byte",
            ByteArray(32) { 7 },
            back.keys.boxPrivateKey.copyBytes(),
        )
    }

    @Test
    fun `a record that will not open after the rename fails loudly`() {
        // The write verifies the record on disk, not only the temporary
        // file. A record that opens once, before the rename, and never again would otherwise be a
        // silent success, so the second read is made and its failure is a named failure.
        val once = CfvOnceSeal()
        assertThrows(VaultWriteFailedException::class.java) {
            CredentialFileVault(file(), once).saveKeys(keysOf(), 4)
        }
        assertEquals(
            "the record must be read twice, once from the temp and once from disk",
            2,
            once.reads,
        )
    }

    @Test
    fun `each read returns a new holder and wiping one leaves the other`() {
        vault().save(1)
        val first = vault().readKeys()!!
        val second = vault().readKeys()!!
        assertNotSame("wiring: a read must give a new holder", first, second)
        first.wipe()
        assertArrayEquals("wiring: the other holder must keep its bytes", dekBytes(), second.keys.dek.bytes)
    }

    @Test
    fun `a new instance on the same file reads the keys after a restart`() {
        vault().save(9)
        val again = CredentialFileVault(file(), AesSessionSeal(CREDENTIAL_VAULT_PURPOSE) { key })
        assertEquals("wiring: the restarted vault must read the version", 9, again.readKeys()!!.keyVersion)
    }

    @Test
    fun `wipeAll deletes the file and is fine when nothing is stored`() {
        vault().wipeAll()
        vault().save(1)
        assertTrue("wiring: the file must exist after a save", file().isFile)
        vault().wipeAll()
        assertFalse("wiring: wipeAll must delete the file", file().exists())
        assertNull("wiring: nothing may be read after wipeAll", vault().readKeys())
    }

    @Test
    fun `wipeAll deletes what an interrupted save left behind`() {
        val vault = vault()
        vault.save(1)
        val temp = File(tmp.root, "credentials.vault.tmp")
        temp.writeBytes(byteArrayOf(1))
        vault.wipeAll()
        assertFalse("app: the keys stay", file().exists())
        assertFalse("app: the temporary file stays", temp.exists())
    }

    @Test
    fun `a failed seal keeps the old value and leaves no temporary file`() {
        vault().save(7)
        assertThrows(IllegalStateException::class.java) {
            CredentialFileVault(file(), CfvFailingSeal()).saveKeys(keysOf(), 8)
        }
        assertEquals("wiring: the old version must stay", 7, vault().readKeys()!!.keyVersion)
        assertFalse("wiring: no temporary file may stay", File(tmp.root, "credentials.vault.tmp").exists())
    }

    @Test
    fun `a failed write keeps the old value and leaves no temporary file`() {
        vault().save(7)
        assertTrue(File(tmp.root, "credentials.vault.tmp").mkdir())
        assertThrows(IOException::class.java) { vault().saveKeys(keysOf(), 8) }
        assertEquals("wiring: the old version must stay", 7, vault().readKeys()!!.keyVersion)
        assertFalse("wiring: no temporary file may stay", File(tmp.root, "credentials.vault.tmp").exists())
    }

    @Test
    fun `the file is named credentials dot vault in the files folder`() {
        assertEquals("wiring: the credentials file name", "credentials.vault", credentialsFile(tmp.root).name)
        assertEquals("wiring: the credentials file folder", tmp.root, credentialsFile(tmp.root).parentFile)
    }

    @Test
    fun `the plain keys are never found in the sealed file`() {
        vault().save(1)
        val sealed = file().readBytes()
        assertFalse("wiring: the data key must not be at rest", contains(sealed, dekBytes()))
        assertFalse("wiring: the box key must not be at rest", contains(sealed, boxBytes()))
        val open = CfvIdentitySeal()
        CredentialFileVault(file(), open).save(1)
        assertTrue(
            "wiring: the search must find a key that is not sealed",
            contains(open.unseal(file().readBytes()), dekBytes()),
        )
    }
}
