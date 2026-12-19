package dev.breaker.shared.api

/**
 * The request to log in.
 *
 * Mirrors the `LoginRequest` schema in the OpenAPI spec.
 * The raw authVerifier is a login credential in its own right — never logged.
 */
data class LoginRequest(
    val username: String,
    val authVerifier: String,
    val deviceName: String? = null,
) {
    init {
        require(username.matches(Regex("^[A-Za-z0-9._-]{1,64}$"))) {
            "username must be 1..64 chars of [A-Za-z0-9._-]"
        }
        require(authVerifier.matches(Regex("^[A-Za-z0-9+/]{43}=$"))) {
            "authVerifier must be base64 that decodes to 32 bytes"
        }
        require(deviceName == null || (deviceName.matches(Regex("[^\\p{Cc}\\uD800-\\uDFFF]{1,64}")) && deviceName.isNotBlank())) {
            "deviceName must be null, or 1..64 code points as sent with no control character, no unpaired surrogate and at least one non-space character"
        }
    }

    override fun toString(): String =
        "LoginRequest(username=$username, authVerifier=<redacted>)"
}
