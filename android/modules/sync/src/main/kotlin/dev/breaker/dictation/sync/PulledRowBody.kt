package dev.breaker.dictation.sync

import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.shared.api.TranscriptionRecord
import dev.breaker.shared.api.sync.SyncBody
import dev.breaker.shared.api.sync.SyncBodyCodec
import dev.breaker.shared.api.sync.SyncBodyException

/** Thrown when a pulled row's body cannot be read. The message never carries record or body text. */
/**
 * A pulled row this reader refused or could not read. [plainRefused] marks a refusal that is the
 * reader's own guard doing its job - a key_version 0 row while keys are held - so that it can be
 * counted apart from [ApplyReport.unreadable]: an operator reading "unreadable" would go hunting a
 * corruption that does not exist and would never see the work this guard did.
 *
 * The flag is a field and not a subtype because the parent class is final and because a subtype
 * caught by a parent catch loses its own count silently, which is the very failure the separate
 * counter exists to prevent. A flag cannot be swallowed by a catch of the parent.
 */
internal class PulledRowException(
    message: String,
    cause: Throwable? = null,
    val plainRefused: Boolean = false,
) : Exception(message, cause)

/**
 * Reads the body of one live pulled record: with no keys, a key_version 0 row is plain base64 and a
 * key_version of 1 or higher is refused; with keys, a key_version 0 row is refused (plaintext is
 * never applied when the phone holds keys) and a key_version of 1 or higher is opened by the port.
 */
internal object PulledRowBody {

    /**
     * Reads [record] and returns its shared body, or throws [PulledRowException]. With no [keys],
     * a key_version of 1 or higher is refused as before and a key_version 0 row reads as plain
     * base64. With [keys], a key_version 0 row is refused and the record is opened by the port and
     * read with the lenient body reader; the opened bytes are zeroed after the read.
     */
    fun read(record: TranscriptionRecord, keys: RecordKeys? = null): SyncBody {
        if (record.deleted) {
            throw PulledRowException("pulled body refused: delete record has no body")
        }
        val keyVersion = record.keyVersion
        if (keyVersion == null) {
            throw PulledRowException("pulled body refused: missing key version")
        }
        if (keyVersion != 0 && keys == null) {
            throw PulledRowException("pulled body refused: key version " + keyVersion + " is not read yet")
        }
        if (keyVersion == 0 && keys != null) {
            throw PulledRowException("pulled body refused: plaintext row while keys are held", plainRefused = true)
        }
        val encrypted = record.encrypted
        if (encrypted == null) {
            throw PulledRowException("pulled body refused: missing encrypted body")
        }
        if (keyVersion != 0 && keys != null) {
            return readSealed(record.clientId, keyVersion, encrypted, keys)
        }
        return try {
            SyncBodyCodec.decodePlain(encrypted)
        } catch (failure: SyncBodyException) {
            throw refused(failure)
        }
    }

    private fun readSealed(clientId: String, keyVersion: Int, encrypted: String, keys: RecordKeys): SyncBody {
        val bytes = keys.open(clientId, keyVersion, encrypted)
            ?: throw PulledRowException("pulled body refused: cannot be opened")
        try {
            return SyncBodyCodec.decodeBody(bytes)
        } catch (failure: SyncBodyException) {
            throw refused(failure)
        } finally {
            bytes.fill(0)
        }
    }

    private fun refused(failure: SyncBodyException): PulledRowException {
        val codecMessage = failure.message
        val message = when {
            codecMessage != null -> "pulled body refused: " + codecMessage
            else -> "pulled body refused: "
        }
        return PulledRowException(message, failure)
    }
}
