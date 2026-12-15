package dev.breaker.server.whisper.worker

import dev.breaker.dictation.seal.SealRefused
import dev.breaker.dictation.seal.SealedBox
import dev.breaker.server.whisper.jobs.SealTargetKey
import dev.breaker.server.whisper.jobs.SealedCopy
import java.util.Base64
import java.util.UUID

/**
 * Makes the sealed copy of one finished result, sealed to the box public key the owner had when
 * the job was enqueued. Returns null when no copy can be made; the job then completes without one.
 */
internal fun interface ResultSealer {
    fun sealFor(accountId: Long, keyText: String, result: String): SealedCopy?
}

/**
 * The largest plaintext, in UTF-8 bytes, that gets a copy. At this size the box is 786,357 bytes
 * and the base64 text 1,048,476 characters, so the intake request body (the JSON wrapper around
 * the text) stays within its 1,048,576-byte cap for an account id of up to 18 digits.
 */
internal const val SEALED_PLAINTEXT_MAX_BYTES: Int = 786_309

/** The smallest and largest box, in bytes, that the sealer hands on. */
internal const val SEALED_BOX_MIN_BYTES: Int = 49
internal const val SEALED_BOX_MAX_BYTES: Int = 786_357

/**
 * The real sealer: it seals the result with the shared seal module and returns the copy. Every
 * refusal, and every other exception, writes one log line made of fixed words, the exception class
 * name and the plaintext byte count, and returns null. The line never holds the key, the result,
 * the forward id or the sealed text.
 */
internal class BoxResultSealer(
    private val newForwardId: () -> String = { UUID.randomUUID().toString() },
    private val log: (String) -> Unit = ::logWorkerLine,
    private val sealedBox: SealedBox = SealedBox(),
) : ResultSealer {
    override fun sealFor(accountId: Long, keyText: String, result: String): SealedCopy? {
        val plaintext: ByteArray = result.toByteArray(Charsets.UTF_8)
        var keyBytes = ByteArray(0)
        try {
            keyBytes = Base64.getDecoder().decode(keyText)
            if (!SealTargetKey.isCanonicalKey(keyBytes, keyText)) throw SealRefused()
            val box: ByteArray = sealedBox.seal(keyBytes, plaintext, SEALED_PLAINTEXT_MAX_BYTES)
            if (box.size < SEALED_BOX_MIN_BYTES || box.size > SEALED_BOX_MAX_BYTES) throw SealRefused()
            val text: String = Base64.getEncoder().encodeToString(box)
            return SealedCopy(newForwardId(), accountId, text)
        } catch (failure: Exception) {
            log("sealed copy refused (" + (failure::class.simpleName ?: "Exception") + "), result bytes " + plaintext.size)
            return null
        } finally {
            keyBytes.fill(0)
            plaintext.fill(0)
        }
    }
}
