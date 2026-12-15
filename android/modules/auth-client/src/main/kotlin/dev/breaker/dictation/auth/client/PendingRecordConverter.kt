package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.DataEncryptionKey

/**
 * Converts the account's records that are still sealed under [previousKey] to the current keys.
 * The app supplies it; the record work belongs to the sync side. Returns true when no record is
 * left sealed under [previousKey], false while some remain. Throws when the conversion fails.
 */
interface PendingRecordConverter {
    fun convertPending(previousKey: DataEncryptionKey, currentKeys: AccountKeys): Boolean
}
