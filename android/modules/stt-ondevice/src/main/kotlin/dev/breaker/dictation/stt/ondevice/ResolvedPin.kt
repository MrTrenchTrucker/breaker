package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry

/** Where the bytes of one download come from. */
enum class PinSource { SERVER, GITHUB }

/**
 * The one address, digest and size a download is held to, whichever source it came from.
 *
 * [sha256] is 64 lowercase hex digits and [sizeBytes] at least 1, so the installer never gets a pin it
 * could not check. A value outside that is refused here, with a message that does not repeat it.
 */
data class ResolvedPin(val url: String, val sha256: String, val sizeBytes: Long, val source: PinSource) {
    init {
        require(isSha256Hex(sha256)) { "a pin needs a digest of 64 lowercase hex digits" }
        require(sizeBytes >= 1L) { "a pin needs a size of at least one byte" }
    }
}

/**
 * [entry] with the address, the digest and the size of this pin; every other field stays.
 *
 * The size in MiB is rounded up, so the download cap made from it always covers the pinned bytes. It
 * stops at the largest Int; the free-space check refuses a file of that size long before.
 */
fun ResolvedPin.applyTo(entry: ModelEntry): ModelEntry =
    entry.copy(
        url = url,
        sha256 = sha256,
        sizeBytes = sizeBytes,
        sizeMb = ((sizeBytes - 1L) / BYTES_PER_MIB + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    )

/** True for exactly 64 characters, each a digit or a lowercase a to f. */
internal fun isSha256Hex(text: String): Boolean =
    text.length == SHA256_HEX_LENGTH && text.all { it in '0'..'9' || it in 'a'..'f' }

private const val SHA256_HEX_LENGTH = 64

private const val BYTES_PER_MIB = 1_048_576L
