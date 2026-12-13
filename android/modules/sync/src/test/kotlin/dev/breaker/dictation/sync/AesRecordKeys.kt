package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.shared.api.sync.RecordFrame
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The [RecordKeys] port over one fixed AES-256 test key and the production [RecordFrame]: a record at
 * key version 1 or higher is the padded standard base64 of nonce (12) || ciphertext || tag (16), with
 * [RecordFrame.aad] - the client id, a newline, the decimal key version - as the associated data.
 * Those are the bytes the phone writes and the bytes it reads back, joined and split by the same
 * production code, so a drain through this port exercises the sealed record it will really build
 * rather than a stand-in for it: a body sealed here cannot be read with `SyncBodyCodec.decodePlain`,
 * and a frame sealed here cannot be opened by anything that does not hold the test key.
 *
 * The one place it leaves the production port is deliberate, and it is the reason it exists at all:
 * seal with no keys **throws** instead of answering null. A rig port that quietly downgraded would
 * reproduce the production defect inside the test rig, in the one place a reviewer is least likely to
 * look, and every drain test would pass on the broken behaviour. Nothing in production uses this
 * class; the standard [ServiceRig] does.
 */
internal class AesRecordKeys(private val log: CallLog = CallLog()) : RecordKeys {

    /** The key version the port reports. Zero means the port holds no keys. */
    var version: Int = 1

    private val nonces = SecureRandom()

    override fun currentKeyVersion(): Int {
        log.add("version")
        return version
    }

    override fun seal(clientId: String, body: ByteArray): SealedRecord {
        if (version < 1) {
            throw IllegalStateException("this port holds no keys and must never fall back to plain")
        }
        log.add("seal")
        return SealedRecord(version, frameOf(clientId, version, body))
    }

    override fun open(clientId: String, keyVersion: Int, encrypted: String): ByteArray? {
        log.add("open")
        val parts = try {
            RecordFrame.split(encrypted)
        } catch (_: Exception) {
            return null
        }
        return try {
            plainOf(clientId, keyVersion, parts)
        } catch (_: Exception) {
            null
        }
    }

    override fun reseal(clientId: String, keyVersion: Int, encrypted: String): SealedRecord? {
        log.add("reseal")
        val plain = when (keyVersion) {
            // The stored form of a key_version 0 row is the plain padded base64 of the body.
            0 -> try {
                Base64.getDecoder().decode(encrypted)
            } catch (_: Exception) {
                return null
            }
            version -> open(clientId, keyVersion, encrypted) ?: return null
            // No previous key is held here, so a row at any other version stays where it is.
            else -> return null
        }
        return try {
            seal(clientId, plain)
        } finally {
            plain.fill(0)
        }
    }

    /**
     * An agent result sealed to the owner's box key. This port holds exactly one key set, so the box
     * is a frame of that key: the box opens and the body is sealed again. Returns null for an empty
     * box or a frame this port cannot open.
     */
    override fun convertSealed(clientId: String, sealedBox: ByteArray): SealedRecord? {
        log.add("convert")
        if (sealedBox.isEmpty()) return null
        val boxText = Base64.getEncoder().encodeToString(sealedBox)
        val opened = open(clientId, version, boxText) ?: return null
        return try {
            seal(clientId, opened)
        } finally {
            opened.fill(0)
        }
    }

    /** The production frame of [body] sealed at [version] under the test key. */
    private fun frameOf(clientId: String, version: Int, body: ByteArray): String {
        val aad = RecordFrame.aad(clientId, version)
        val nonce = ByteArray(RecordFrame.NONCE_BYTES).also { nonces.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, TEST_KEY, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        val sealedBytes = cipher.doFinal(body)
        return try {
            val tagStart = sealedBytes.size - RecordFrame.TAG_BYTES
            RecordFrame.join(
                nonce,
                sealedBytes.copyOfRange(0, tagStart),
                sealedBytes.copyOfRange(tagStart, sealedBytes.size),
            )
        } finally {
            sealedBytes.fill(0)
            nonce.fill(0)
        }
    }

    /** The body bytes of [parts] opened at [keyVersion] under the test key. */
    private fun plainOf(clientId: String, keyVersion: Int, parts: dev.breaker.shared.api.sync.RecordFrameParts): ByteArray {
        val aad = RecordFrame.aad(clientId, keyVersion)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, TEST_KEY, GCMParameterSpec(TAG_BITS, parts.nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(parts.ciphertext + parts.tag)
    }

    private companion object {
        const val AES_GCM = "AES/GCM/NoPadding"
        const val TAG_BITS = 128

        /** A fixed 256-bit test key. A constant is right here: a test port that rotates keys per run would make frames unreproducible. */
        val TEST_KEY: SecretKeySpec = SecretKeySpec(
            byteArrayOf(
                0x1F, 0x2E, 0x3D, 0x4C, 0x5B, 0x6A, 0x79, 0x88.toByte(),
                0x97.toByte(), 0xA6.toByte(), 0xB5.toByte(), 0xC4.toByte(), 0xD3.toByte(), 0xE2.toByte(), 0xF1.toByte(), 0x0E,
                0x21, 0x32, 0x43, 0x54, 0x65, 0x76, 0x87.toByte(), 0x98.toByte(),
                0xA9.toByte(), 0xBA.toByte(), 0xCB.toByte(), 0xDC.toByte(), 0xED.toByte(), 0xFE.toByte(), 0x0F, 0x10,
            ),
            "AES",
        )
    }
}