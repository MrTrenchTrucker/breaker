package dev.breaker.dictation.core.port

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.StoredAccountKeys

/**
 * Where the account keys are kept on the phone between sign-ins. It holds the keys only; the
 * session is kept elsewhere, by the auth client's session vault. The app implements it with a sealed file.
 *
 * No member ever logs or prints a key or a version.
 */
interface CredentialVault {
    /**
     * Store the data-encryption key and the box private key of [keys] with [keyVersion],
     * replacing any earlier keys, and do what [previous] says with the stored previous data key.
     * It copies what it is given, so the caller wipes its own copy right after the call. It throws
     * when it cannot store.
     *
     * [previous] defaults to [PreviousKeySlot.Keep], so a caller that does not mention the previous
     * key carries the stored previous slot over unchanged and cannot drop it by omission. Dropping
     * is a destructive signal reserved for an explicit re-key completion, never for silence.
     */
    fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: PreviousKeySlot = PreviousKeySlot.Keep)

    /**
     * The stored keys with their version, or null when nothing is stored or the store cannot be
     * read. Every call returns a new holder (a copy); the caller owns it and wipes it when done.
     */
    fun readKeys(): StoredAccountKeys?

    /**
     * Remove the stored keys and their version. It is safe when nothing is stored, and it throws
     * when it cannot remove.
     */
    fun wipeAll()
}
