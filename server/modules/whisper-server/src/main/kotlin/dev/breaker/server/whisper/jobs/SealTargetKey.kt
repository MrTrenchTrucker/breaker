package dev.breaker.server.whisper.jobs

import java.util.Base64

/**
 * The one rule for the box public key a job carries as its seal target. The key is canonical when
 * its text is standard base64 of exactly [KEY_BYTES] raw bytes, and encoding those bytes again gives
 * back the very same text, so no second spelling of one key gets through. The check at enqueue and the check
 * in the sealer both go through this object, so those two cannot drift apart.
 */
internal object SealTargetKey {
    const val KEY_BYTES: Int = 32

    /** True when [keyBytes] is exactly [KEY_BYTES] long and standard base64 of those bytes is [keyText]. */
    fun isCanonicalKey(keyBytes: ByteArray, keyText: String): Boolean =
        keyBytes.size == KEY_BYTES && Base64.getEncoder().encodeToString(keyBytes) == keyText

    /** True when [keyText] decodes as base64 to a canonical key; false when it does not decode at all. */
    fun isCanonical(keyText: String): Boolean {
        val keyBytes: ByteArray = try {
            Base64.getDecoder().decode(keyText)
        } catch (failure: IllegalArgumentException) {
            return false
        }
        return isCanonicalKey(keyBytes, keyText)
    }
}
