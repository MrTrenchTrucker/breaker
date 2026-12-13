package dev.breaker.dictation.core.model

/**
 * The account keys as the key store holds them, with the version of the key set they belong to,
 * the previous data key that lets records sealed under an older version still open, and the state
 * of that previous key.
 *
 * The keys live only inside this object. The constructor checks the version first, then builds
 * its own copy of both keys, so the arrays you pass in are never held and never changed by this
 * class. [wipe] zeroes the keys this object holds, the previous data key it holds, and never
 * touches your arrays. Whoever gets a holder from the store owns it and should wipe it when done.
 *
 * The previous data key ([previousDek], [previousKeyVersion]) is the key records were sealed under
 * before a password change. It is kept so those older records can still be opened, and is dropped
 * only when the re-key is provably complete. [previousKeyUnreadable] records that the server
 * reported a previous key the phone could not open: the login still completed and nothing stored
 * was destroyed, but the older records stay unreadable until the server fixes the row. It is a
 * named state on the record, never an exception, and it carries no version, byte or key id.
 *
 * This is a plain class, not a data class, so there is no generated `toString` or `copy` that
 * could print or duplicate the keys, and no value equality: two holders are equal only if they
 * are the same object. To compare the contents, compare the bytes of [keys].
 */
class StoredAccountKeys(
    keys: AccountKeys,
    val keyVersion: Int,
    previousDek: DataEncryptionKey? = null,
    val previousKeyVersion: Int? = null,
    val previousKeyUnreadable: Boolean = false,
) {
    /** The keys this object holds: its own copy, not the one passed in. */
    val keys: AccountKeys

    /** The previous data key this object holds: its own copy, or null when there is none. */
    val previousDek: DataEncryptionKey?

    init {
        require(keyVersion >= 0) { "A key version cannot be negative" }
        require(previousKeyVersion == null || previousKeyVersion >= 0) {
            "A previous key version cannot be negative"
        }
        this.keys = AccountKeys(
            DataEncryptionKey(keys.dek.bytes.copyOf()),
            BoxPrivateKey(keys.boxPrivateKey.copyBytes()),
        )
        this.previousDek = previousDek?.let { DataEncryptionKey(it.bytes.copyOf()) }
    }

    /** True when a previous data key is held. */
    val hasPreviousDek: Boolean get() = previousDek != null

    /**
     * Zero the keys this object holds and the previous data key it holds. The arrays the caller
     * passed in are not touched.
     */
    fun wipe() {
        keys.wipe()
        previousDek?.wipe()
    }

    /** Never prints the keys, the versions or the previous-key state. */
    override fun toString(): String = "StoredAccountKeys(redacted)"
}