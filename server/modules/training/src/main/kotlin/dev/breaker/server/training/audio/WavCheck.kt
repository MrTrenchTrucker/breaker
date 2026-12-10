package dev.breaker.server.training.audio

/**
 * Whether a stored sample is a usable training clip: a RIFF/WAVE file whose fmt chunk says PCM,
 * one channel, 16000 Hz and 16 bits, followed by a data chunk with at least one whole frame.
 * That is the take format of ADR-051 B.
 *
 * The upload does not run this check (the contract's 400 names only the kind, the id and an
 * empty body, ADR-057): a sample that fails it is stored, then skipped by the job, and so counts
 * toward too_few_samples. Nothing here throws for bad bytes; the answer is false.
 */
internal object WavCheck {
    private const val PCM = 1
    private const val CHANNELS = 1
    private const val RATE = 16_000
    private const val BITS = 16

    fun isTrainingClip(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        if (!tag(bytes, 0, "RIFF") || !tag(bytes, 8, "WAVE")) return false
        var offset = 12
        var formatOk = false
        while (offset + 8 <= bytes.size) {
            val size = le32(bytes, offset + 4)
            if (size < 0) return false
            val body = offset + 8
            when {
                tag(bytes, offset, "fmt ") -> {
                    if (size < 16 || body + 16 > bytes.size) return false
                    formatOk = le16(bytes, body) == PCM &&
                        le16(bytes, body + 2) == CHANNELS &&
                        le32(bytes, body + 4) == RATE &&
                        le16(bytes, body + 14) == BITS
                    if (!formatOk) return false
                }
                tag(bytes, offset, "data") -> {
                    // The data must follow a good fmt chunk and hold at least one 2-byte frame.
                    val available = minOf(size.toLong(), (bytes.size - body).toLong())
                    return formatOk && available >= 2
                }
            }
            // Chunks are padded to an even size.
            val next = body.toLong() + size + (size and 1)
            if (next > Int.MAX_VALUE) return false
            offset = next.toInt()
        }
        return false
    }

    private fun tag(bytes: ByteArray, at: Int, text: String): Boolean =
        at + 4 <= bytes.size && (0 until 4).all { bytes[at + it] == text[it].code.toByte() }

    private fun le16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    // A size above Int.MAX_VALUE comes back negative, which the caller refuses.
    private fun le32(bytes: ByteArray, at: Int): Int =
        le16(bytes, at) or (le16(bytes, at + 2) shl 16)
}
