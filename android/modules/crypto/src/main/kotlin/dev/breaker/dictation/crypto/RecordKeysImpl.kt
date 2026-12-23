package dev.breaker.dictation.crypto

import dev.breaker.dictation.core.model.CipherText
import dev.breaker.dictation.core.model.SealedAgentResult
import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.AccountKeyService
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.shared.api.sync.RecordFrame
import dev.breaker.shared.api.sync.SyncBodyCodec
import java.util.Base64

/**
 * The core [RecordKeys] port over the account keys at rest ([CredentialVault]) and the built
 * AES-256-GCM and sealed-box operations of [AccountKeyService] (ADR-006 P1, P2; ADR-018).
 *
 * A record at key version 1 or higher is the standard padded base64 of nonce (12) || ciphertext ||
 * tag (16), joined and split by the shared [RecordFrame]; the associated data is [RecordFrame.aad]
 * (the client id, a newline, the decimal key version). The key version is the one stored with the
 * keys. The current key set is held, and the previous one for as long as the vault carries it, so
 * a record at the current version is opened and resealed with it and a record at the stored
 * previous version is resealed from the previous key to the current one; a record at any other key
 * version is never opened or resealed here (null), and it stays on the server.
 *
 * Every member reads the keys afresh, wipes the holder before it returns, zeroes every plaintext copy
 * it made, never writes the caller's arrays, never throws and never logs. It holds no state, so it
 * needs no lock.
 */
class RecordKeysImpl(
    private val keys: AccountKeyService,
    private val vault: CredentialVault,
) : RecordKeys {

    override fun currentKeyVersion(): Int = withKeys { it.keyVersion } ?: 0

    override fun seal(clientId: String, body: ByteArray): SealedRecord? = withKeys { stored ->
        val version = stored.keyVersion
        if (version < 1) return@withKeys null
        val sealed = keys.encryptBytes(body, stored.keys.dek, RecordFrame.aad(clientId, version))
        recordOf(version, sealed)
    }

    override fun open(clientId: String, keyVersion: Int, encrypted: String): ByteArray? = withKeys { stored ->
        if (keyVersion < 1 || keyVersion != stored.keyVersion) return@withKeys null
        keys.decryptBytes(cipherOf(encrypted), stored.keys.dek, RecordFrame.aad(clientId, keyVersion))
    }

    override fun reseal(clientId: String, keyVersion: Int, encrypted: String): SealedRecord? = withKeys { stored ->
        val version = stored.keyVersion
        if (version < 1) return@withKeys null
        val newAad = RecordFrame.aad(clientId, version)
        when (keyVersion) {
            0 -> {
                SyncBodyCodec.decodePlain(encrypted)
                val plain = Base64.getDecoder().decode(encrypted)
                try {
                    recordOf(version, keys.encryptBytes(plain, stored.keys.dek, newAad))
                } finally {
                    plain.fill(0)
                }
            }
            version -> {
                val dek = stored.keys.dek
                recordOf(version, keys.reencrypt(cipherOf(encrypted), dek, newAad, dek, newAad))
            }
            else -> {
                // The previous key, when the vault carries one at exactly this version: open the
                // record with the previous data key and seal it again with the current one. A row
                // at any other version - no previous key at all, or one at a different version -
                // is left on the server, exactly as before.
                val previous = stored.previousDek ?: return@withKeys null
                if (keyVersion != stored.previousKeyVersion) return@withKeys null
                val oldAad = RecordFrame.aad(clientId, keyVersion)
                recordOf(
                    version,
                    keys.reencrypt(cipherOf(encrypted), previous, oldAad, stored.keys.dek, newAad),
                )
            }
        }
    }

    override fun convertSealed(clientId: String, sealedBox: ByteArray): SealedRecord? = withKeys { stored ->
        val version = stored.keyVersion
        if (version < 1 || sealedBox.isEmpty()) return@withKeys null
        val aad = RecordFrame.aad(clientId, version)
        val box = SealedAgentResult(sealedBox)
        recordOf(version, keys.unsealAndReencrypt(box, stored.keys.boxPrivateKey, stored.keys.dek, aad))
    }

    override fun sealedConvertible(sealedBox: ByteArray): Boolean? = withKeys { stored ->
        if (stored.keyVersion < 1) return@withKeys null
        // An empty box holds nothing to open, and the core value type takes no empty array.
        if (sealedBox.isEmpty()) return@withKeys false
        keys.sealedConvertible(SealedAgentResult(sealedBox), stored.keys.boxPrivateKey)
    }

    /**
     * Runs [block] with the stored keys and wipes them afterwards. No keys, an unreadable store, and
     * any failure inside [block] all give null; nothing is thrown and nothing says why.
     */
    private inline fun <T> withKeys(block: (StoredAccountKeys) -> T?): T? {
        val stored = try {
            vault.readKeys()
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            block(stored)
        } catch (_: Exception) {
            null
        } finally {
            stored.wipe()
        }
    }

    private fun cipherOf(encrypted: String): CipherText {
        val parts = RecordFrame.split(encrypted)
        return CipherText(parts.ciphertext, parts.nonce, parts.tag)
    }

    private fun recordOf(version: Int, sealed: CipherText): SealedRecord =
        SealedRecord(version, RecordFrame.join(sealed.nonce, sealed.ciphertext, sealed.tag))
}
