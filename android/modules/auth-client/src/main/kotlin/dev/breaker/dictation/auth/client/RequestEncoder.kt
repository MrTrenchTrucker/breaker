package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.KdfRefusal
import dev.breaker.dictation.core.model.KdfRefused
import dev.breaker.shared.api.LoginRequest
import dev.breaker.shared.api.RegisterRequest
import dev.breaker.shared.api.SaltRequest

/**
 * Hand-rolled wire mapping, SyncBodyCodec style: fixed key order, no whitespace, snake_case keys.
 * Requests serialise as a JSON OBJECT - each body is wrapped in outer { ... } - the schema's field
 * names and order; a drift in field name or order fails the matching test. No JSON library is used.
 */
internal object RequestEncoder {
    // Escapes a string for use inside wire JSON, matching the sync body writer's escape set so that
    // control characters and quotes never produce invalid JSON on the wire.
    private fun jsonStr(s: String): String {
        val b = StringBuilder()
        b.append('"')
        for (c in s) {
            when (c.code) {
                '"'.code -> b.append("\\\"")
                '\\'.code -> b.append("\\\\")
                0x08 -> b.append("\\b")
                0x0C -> b.append("\\f")
                0x0A -> b.append("\\n")
                0x0D -> b.append("\\r")
                0x09 -> b.append("\\t")
                else -> {
                    if (c.code < 0x20) {
                        val hex = c.code.toString(16).padStart(4, '0')
                        b.append("\\u").append(hex)
                    } else {
                        b.append(c)
                    }
                }
            }
        }
        b.append('"')
        return b.toString()
    }

    fun encodeRegister(req: RegisterRequest): ByteArray {
        val kdf = req.kdfParams
        val body = buildString {
            append("{")
            append("\"username\":")
            append(jsonStr(req.username))
            append(",\"salt\":")
            append(jsonStr(req.salt))
            append(",\"kdf_params\":{")
            append("\"memory_kib\":")
            append(kdf.memoryKib)
            append(",\"iterations\":")
            append(kdf.iterations)
            append(",\"parallelism\":")
            append(kdf.parallelism)
            append("},\"kdf_version\":")
            append(refuseInvalidVersion(req.kdfVersion))
            append(",\"auth_verifier\":")
            append(jsonStr(req.authVerifier))
            // The optional first-admin install code is appended last, only when present, so a
            // registration without one serialises to the exact bytes it always did. It is read once
            // into a local: the DTO lives in another module, so its property cannot be smart-cast.
            val code = req.installCode
            if (code != null) {
                append(",\"install_code\":")
                append(jsonStr(code))
            }
            append("}")
        }
        return body.encodeToByteArray()
    }

    fun encodeSalt(req: SaltRequest): ByteArray {
        val body = buildString {
            append("{")
            append("\"username\":")
            append(jsonStr(req.username))
            append("}")
        }
        return body.encodeToByteArray()
    }

    fun encodeLogin(req: LoginRequest): ByteArray {
        val body = buildString {
            append("{")
            append("\"username\":")
            append(jsonStr(req.username))
            append(",\"auth_verifier\":")
            append(jsonStr(req.authVerifier))
            // The optional device name is appended last, only when present, so a sign-in without one
            // keeps its bytes. It is read once into a local: the DTO lives in another module.
            val name = req.deviceName
            if (name != null) {
                append(",\"device_name\":")
                append(jsonStr(name))
            }
            append("}")
        }
        return body.encodeToByteArray()
    }

    /**
     * The body of the first key upload: the members wrapped_dek, wrapped_box_privkey and box_pubkey,
     * in that order, each as standard padded base64. The base64 text is a String and cannot be zeroed.
     */
    fun encodeKeys(wrappedDek: ByteArray, wrappedBoxPrivkey: ByteArray, boxPubkey: ByteArray): ByteArray {
        val encoder = java.util.Base64.getEncoder()
        val body = buildString {
            append("{")
            append("\"wrapped_dek\":")
            append(jsonStr(encoder.encodeToString(wrappedDek)))
            append(",\"wrapped_box_privkey\":")
            append(jsonStr(encoder.encodeToString(wrappedBoxPrivkey)))
            append(",\"box_pubkey\":")
            append(jsonStr(encoder.encodeToString(boxPubkey)))
            append("}")
        }
        return body.encodeToByteArray()
    }

    /**
     * The body of the hand-off exchange: the members code and secret, then device_name only when
     * [deviceName] is not null. Every string goes through the same escaping as the other bodies.
     */
    fun encodeHandoffExchange(code: String, secret: String, deviceName: String?): ByteArray {
        val body = buildString {
            append("{")
            append("\"code\":")
            append(jsonStr(code))
            append(",\"secret\":")
            append(jsonStr(secret))
            if (deviceName != null) {
                append(",\"device_name\":")
                append(jsonStr(deviceName))
            }
            append("}")
        }
        return body.encodeToByteArray()
    }

    /**
     * The body of the password change: the ten required members in the server's fixed order. The
     * verifiers and the wrapped keys travel as standard padded base64 texts, the counts and
     * versions as plain integers. kdf_version passes the same guard as registration. The byte
     * members belong to the caller, which zeroes them after the call; the base64 texts are
     * Strings and cannot be zeroed here. Callers validate the values; this function formats.
     */
    fun encodeChangePassword(
        oldVerifier: String,
        newSalt: ByteArray,
        memoryKib: Int,
        iterations: Int,
        parallelism: Int,
        kdfVersion: Int,
        newVerifier: String,
        newWrappedDek: ByteArray,
        newWrappedBoxPrivkey: ByteArray,
        newBoxPubkey: ByteArray,
        newKeyVersion: Int,
        prevWrappedDek: ByteArray,
    ): ByteArray {
        val encoder = java.util.Base64.getEncoder()
        val body = buildString {
            append("{")
            append("\"old_auth_verifier\":")
            append(jsonStr(oldVerifier))
            append(",\"new_salt\":")
            append(jsonStr(encoder.encodeToString(newSalt)))
            append(",\"new_kdf_params\":{\"memory_kib\":")
            append(memoryKib)
            append(",\"iterations\":")
            append(iterations)
            append(",\"parallelism\":")
            append(parallelism)
            append("},\"new_kdf_version\":")
            append(refuseInvalidVersion(kdfVersion))
            append(",\"new_auth_verifier\":")
            append(jsonStr(newVerifier))
            append(",\"new_wrapped_dek\":")
            append(jsonStr(encoder.encodeToString(newWrappedDek)))
            append(",\"new_wrapped_box_privkey\":")
            append(jsonStr(encoder.encodeToString(newWrappedBoxPrivkey)))
            append(",\"new_box_pubkey\":")
            append(jsonStr(encoder.encodeToString(newBoxPubkey)))
            append(",\"new_key_version\":")
            append(newKeyVersion)
            append(",\"prev_wrapped_dek\":")
            append(jsonStr(encoder.encodeToString(prevWrappedDek)))
            append("}")
        }
        return body.encodeToByteArray()
    }

    /**
     * The body of completing an admin reset: the six required members in the order the server's
     * parse code names them, then device_name only when [deviceName] is not null. The salt and
     * the verifier travel as their standard padded base64 texts, the username, the reset code
     * and the device name as escaped strings, the KDF counts as plain integers. kdf_version passes the same guard as registration. The reset code belongs to the
     * caller, which zeroes the array it came from; the texts here are Strings and cannot be
     * zeroed. Callers validate the values; this function formats.
     */
    fun encodeCompleteReset(
        username: String,
        resetCode: String,
        saltText: String,
        memoryKib: Int,
        iterations: Int,
        parallelism: Int,
        kdfVersion: Int,
        authVerifierText: String,
        deviceName: String? = null,
    ): ByteArray {
        val body = buildString {
            append("{")
            append("\"username\":")
            append(jsonStr(username))
            append(",\"reset_code\":")
            append(jsonStr(resetCode))
            append(",\"salt\":")
            append(jsonStr(saltText))
            append(",\"kdf_params\":{\"memory_kib\":")
            append(memoryKib)
            append(",\"iterations\":")
            append(iterations)
            append(",\"parallelism\":")
            append(parallelism)
            append("},\"kdf_version\":")
            append(refuseInvalidVersion(kdfVersion))
            append(",\"auth_verifier\":")
            append(jsonStr(authVerifierText))
            if (deviceName != null) {
                append(",\"device_name\":")
                append(jsonStr(deviceName))
            }
            append("}")
        }
        return body.encodeToByteArray()
    }

    // Register carries kdf_version; a value other than 1 is refused before any wire byte.
    private fun refuseInvalidVersion(v: Int): String =
        if (v == KdfGuard.ALLOWED_VERSION) v.toString() else throw KdfRefused(KdfRefusal.UNSUPPORTED_VERSION)
}
