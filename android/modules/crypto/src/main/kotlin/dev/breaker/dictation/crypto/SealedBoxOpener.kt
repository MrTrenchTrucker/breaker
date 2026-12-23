package dev.breaker.dictation.crypto

import dev.breaker.dictation.core.model.CryptoRefused
import dev.breaker.dictation.seal.SealRefused
import dev.breaker.dictation.seal.SealedBox

/**
 * The one production sealed box. [SealedBox] keeps no state between [SealedBox.open] calls, so a
 * single instance serves every open and is built once, not per call.
 */
private val productionSealedBox = SealedBox()

/** The bytes inside [KNOWN_BOX_HEX]. */
private const val KNOWN_BOX_TEXT = "opener-check"

/**
 * A libsodium `crypto_box_seal` box of [KNOWN_BOX_TEXT], made once outside the app for the key
 * whose byte i is i + 1. Neither the key nor the text is a secret: the box only shows that the
 * opener works.
 */
private const val KNOWN_BOX_HEX =
    "1eecc852d9f561c6cd95af2c2844c35f7143515781d0214f08b746c3fbe04279" +
        "270fde2ef3f2a1316a23d5f16dd729d7a751f682156f1f3e7ae34849"

/**
 * Opens a sealed box: the seam the phone's tests replace. It is the whole open call, not a piece
 * of the crypto, because the body cipher is internal to the shared module and stays there.
 */
internal fun interface BoxOpener {
    fun open(box: ByteArray, recipientPrivateKey: ByteArray): ByteArray
}

/**
 * The phone's mapping wrapper over the shared sealed-box module `shared/modules/seal`.
 *
 * This class is deliberately THIN: it holds no crypto of its own. [open] calls the shared
 * [SealedBox.open] and maps the module's [SealRefused] to the phone's one plain [CryptoRefused],
 * so [CryptoServiceImpl] and [AccountKeyServiceImpl] and their callers keep the refusal they have
 * always had. The sealed-box open, the HSalsa20 primitive and the sealer live in
 * `shared/modules/seal`; nothing about the box construction is reimplemented here.
 *
 * [opener] is the test seam, replaced only in tests through the constructor.
 */
internal class SealedBoxOpener(
    private val opener: BoxOpener = BoxOpener { box, key -> productionSealedBox.open(box, key) },
) {
    /**
     * The message inside [box], opened with [recipientPrivateKey] (exactly 32 bytes).
     *
     * Throws [CryptoRefused] for a box shorter than 48 bytes, a key that is not 32 bytes, a
     * low-order ephemeral key (an all-zero shared secret), a wrong tag and any library error.
     */
    fun open(box: ByteArray, recipientPrivateKey: ByteArray): ByteArray =
        try {
            opener.open(box, recipientPrivateKey)
        } catch (refused: SealRefused) {
            throw CryptoRefused()
        }

    /**
     * Whether [box] opens with [recipientPrivateKey] and [accept] takes the opened bytes. A refusal
     * to open counts as false only when the same opener opens the known box; otherwise the opener
     * is broken and [CryptoRefused] is thrown. The opened bytes are zeroed here.
     */
    fun opens(box: ByteArray, recipientPrivateKey: ByteArray, accept: (ByteArray) -> Boolean): Boolean {
        val plain = try {
            open(box, recipientPrivateKey)
        } catch (refused: CryptoRefused) {
            checkKnownBox()
            return false
        }
        return try {
            accept(plain)
        } finally {
            plain.fill(0)
        }
    }

    /** Opens the known box, and throws [CryptoRefused] unless the known bytes come back. */
    private fun checkKnownBox() {
        val box = ByteArray(KNOWN_BOX_HEX.length / 2) { i ->
            KNOWN_BOX_HEX.substring(2 * i, 2 * i + 2).toInt(16).toByte()
        }
        val key = ByteArray(32) { i -> (i + 1).toByte() }
        var plain = ByteArray(0)
        try {
            plain = open(box, key)
            if (!plain.contentEquals(KNOWN_BOX_TEXT.toByteArray(Charsets.US_ASCII))) throw CryptoRefused()
        } finally {
            key.fill(0)
            plain.fill(0)
        }
    }
}
