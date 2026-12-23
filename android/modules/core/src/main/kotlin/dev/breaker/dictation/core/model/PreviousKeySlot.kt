package dev.breaker.dictation.core.model

/**
 * What [dev.breaker.dictation.core.port.CredentialVault.saveKeys] does with the stored PREVIOUS
 * data key when it writes the current keys. A password change can leave records sealed under an
 * older key version; the phone keeps that older key (the "previous" key) so those records can
 * still be opened, and drops it only when the re-key is provably complete.
 *
 * The three cases, and why the default is [Keep]:
 * - [Keep] (the default): the stored previous slot is carried over unchanged. A caller that does
 *   not mention the previous key cannot drop it by omission, because dropping is a destructive
 *   signal reserved for an explicit completion. Retention is therefore the safe default and a
 *   two-argument [saveKeys] call keeps whatever previous key is already stored.
 * - [Set]: write this previous data key at [version]. Written by the sign-in flow after it has
 *   opened a previous key the server reported, and by a password change, which keeps the data key
 *   it replaces. The reader takes 1 <= version < the current version; version 0 stands for no
 *   previous key, and a version at or above the current one is refused.
 * - [Drop]: remove the previous slot and zero its bytes. Written when the converter the app
 *   supplies reports that no record is left sealed under the previous key, and by a sign-in when
 *   the stored session is of another account or cannot be read. A login reply that
 *   names no previous wrap does not drop it: the held key is kept until the converter is done.
 *
 * [Set] is deliberately NOT a data class and does not hand out the array it holds, for the same
 * reason [StoredAccountKeys] is not one: a previous data key is as sensitive as a current one, so
 * there is no generated toString, copy or value equality that could print or duplicate it, and no
 * getter that returns the internal array. [bytes] returns a fresh copy the caller owns and zeroes;
 * use [useDek] for a short-lived read that zeroes the copy after the block.
 */
sealed interface PreviousKeySlot {
    /** Carry the stored previous slot over unchanged. The default, so omission cannot drop it. */
    object Keep : PreviousKeySlot

    /**
     * Write [dek] as the previous data key at [version]. The bytes are copied in on construction,
     * so the caller's array is never held; [bytes] hands out a fresh copy the caller owns.
     */
    class Set(version: Int, dek: ByteArray) : PreviousKeySlot {
        /** The key version this previous data key belongs to. */
        val version: Int = version

        private val held: ByteArray = dek.copyOf()

        init {
            require(version >= 0) { "A previous key version cannot be negative" }
            require(held.size == KEY_BYTES) { "A previous data key must be 32 bytes" }
        }

        /** The length of the held key, in bytes. */
        val size: Int get() = held.size

        /** A fresh copy of the held key. The caller owns it and zeroes it when done. */
        fun bytes(): ByteArray = held.copyOf()

        /**
         * Runs [block] with the held key and zeroes the copy it was given afterwards. The held key
         * itself is never handed out and never zeroed here; the caller's copy dies with the block.
         */
        fun useDek(block: (ByteArray) -> Unit) {
            val copy = held.copyOf()
            try {
                block(copy)
            } finally {
                copy.fill(0)
            }
        }

        /** Zero the held key. Call when the slot is done with it. */
        fun wipe() {
            held.fill(0)
        }

        /** Never prints the version or the key. */
        override fun toString(): String = "PreviousKeySlot.Set(redacted)"

        private companion object {
            const val KEY_BYTES: Int = 32
        }
    }

    /** Remove the previous slot and zero its bytes. Only on an explicit completion signal. */
    object Drop : PreviousKeySlot
}