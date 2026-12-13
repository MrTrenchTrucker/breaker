package dev.breaker.dictation.crypto

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault

/**
 * An in-memory [CredentialVault] for the [RecordKeysImpl] tests. It holds one key set and its version,
 * hands out a new [StoredAccountKeys] on every read (as the real vault does), and remembers every holder
 * it handed out so a test can prove the port wiped each one. [failReads] makes every read throw.
 */
internal class MemoryVault(
    private val dek: ByteArray?,
    private val box: ByteArray?,
    private val version: Int,
) : CredentialVault {
    val handedOut = mutableListOf<StoredAccountKeys>()
    var failReads = false

    override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: dev.breaker.dictation.core.model.PreviousKeySlot) = error("the record keys port never saves keys")

    override fun readKeys(): StoredAccountKeys? {
        if (failReads) throw IllegalStateException("vault unreadable")
        if (dek == null || box == null) return null
        val holder = StoredAccountKeys(AccountKeys(DataEncryptionKey(dek.copyOf()), BoxPrivateKey(box)), version)
        handedOut += holder
        return holder
    }

    override fun wipeAll() = error("the record keys port never wipes the vault")

    /** True when every holder handed out so far has both keys zeroed. */
    fun everyHolderWiped(): Boolean =
        handedOut.all { holder ->
            holder.keys.dek.bytes.all { it == 0.toByte() } &&
                holder.keys.boxPrivateKey.copyBytes().all { it == 0.toByte() }
        }
}
