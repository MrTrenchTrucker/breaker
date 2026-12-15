package dev.breaker.server.whisper.jobs

// One sealed copy of a finished result, waiting for delivery to the owner. It holds sealed text
// only. The plaintext result is never kept in this class, and the text is never shown in a message.
internal class SealedCopy(val forwardId: String, val accountId: Long, val sealedB64: String) {
    init {
        require(isCanonicalUuid(forwardId)) { "whisper-server: the forward id must be a lowercase canonical UUID" }
        require(accountId > 0) { "whisper-server: the account id must be positive" }
        require(isSealedBase64(sealedB64)) { "whisper-server: the sealed copy is not valid sealed-box base64" }
    }

    override fun toString(): String = "SealedCopy(forwardId=$forwardId, accountId=$accountId, sealed=redacted)"

    companion object {
        const val MIN_SEALED_B64_CHARS: Int = 68
        const val MAX_SEALED_B64_CHARS: Int = 1_048_492
    }
}

// A canonical UUID: 36 characters, hyphens at positions 8, 13, 18 and 23, and every other character
// a lower-case hexadecimal digit.
private fun isCanonicalUuid(text: String): Boolean {
    if (text.length != 36) return false
    for (index in text.indices) {
        val character = text[index]
        val hyphenPosition = index == 8 || index == 13 || index == 18 || index == 23
        val valid = if (hyphenPosition) {
            character == '-'
        } else {
            character in '0'..'9' || character in 'a'..'f'
        }
        if (!valid) return false
    }
    return true
}

// Standard base64: a length within the bounds and a multiple of 4, letters, digits, plus and slash,
// then at most two equals signs at the very end.
private fun isSealedBase64(text: String): Boolean {
    if (text.length < SealedCopy.MIN_SEALED_B64_CHARS || text.length > SealedCopy.MAX_SEALED_B64_CHARS) {
        return false
    }
    if (text.length % 4 != 0) return false
    val body = text.trimEnd('=')
    if (text.length - body.length > 2) return false
    for (character in body) {
        val valid = character in 'A'..'Z' ||
            character in 'a'..'z' ||
            character in '0'..'9' ||
            character == '+' ||
            character == '/'
        if (!valid) return false
    }
    return true
}
