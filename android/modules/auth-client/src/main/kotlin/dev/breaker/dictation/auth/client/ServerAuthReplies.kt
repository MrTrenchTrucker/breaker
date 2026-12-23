package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.shared.api.LoginResponse
import dev.breaker.shared.api.SaltResponse

/**
 * Maps the status and the body of the salt and login replies to the service's results. A reply
 * that cannot be parsed is an unreadable reply; a refusal from the key-derivation guard is not
 * caught here and reaches the caller unchanged.
 */
internal object ServerAuthReplies {
    /**
     * Reads the Retry-After header of a 429: seconds only, digits only (no sign, no decimal, no
     * other script), spaces around it trimmed, 1..3600. A missing, repeated, empty, non-numeric or
     * out-of-range value is no number (null). The header name is matched without regard to case.
     */
    internal fun retryAfterSeconds(headers: List<Pair<String, String>>): Int? {
        val values = headers.filter { it.first.equals("Retry-After", ignoreCase = true) }.map { it.second }
        if (values.size != 1) return null
        val text = values[0].trim()
        if (text.isEmpty()) return null
        if (!text.all { it in '0'..'9' }) return null
        val seconds = text.toIntOrNull() ?: return null
        return if (seconds in 1..3600) seconds else null
    }

    /** The salt reply: 200 is parsed, 404 means no such account, 429 is rate limited, any other status is a server error. */
    fun salt(reply: AuthHttpReply): SaltResponse = when (reply.status) {
        200 -> parsedSalt(reply)
        404 -> throw AuthFailure(AuthFailureReason.NO_SUCH_ACCOUNT)
        429 -> throw AuthFailure(AuthFailureReason.RATE_LIMITED, retryAfterSeconds(reply.headers))
        else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
    }

    /** The login reply: 200 is parsed, 401 means bad credentials, 423 is a locked name, 429 is rate limited, any other status is a server error. */
    fun login(reply: AuthHttpReply): LoginResponse = when (reply.status) {
        200 -> parsedLogin(reply)
        401 -> throw AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        423 -> throw AuthFailure(AuthFailureReason.NAME_LOCKED)
        429 -> throw AuthFailure(AuthFailureReason.RATE_LIMITED, retryAfterSeconds(reply.headers))
        else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
    }

    /**
     * The keys upload reply: 200 gives the new key version, 409 gives null (the account already has keys
     * or waits for a reset, so the caller logs in again), 429 is rate limited, 400, 401, 403 and 413 are
     * a refused upload, any other status is a server error.
     */
    fun keys(reply: AuthHttpReply): Int? = when (reply.status) {
        200 -> parsedKeys(reply)
        409 -> null
        429 -> throw AuthFailure(AuthFailureReason.RATE_LIMITED, retryAfterSeconds(reply.headers))
        400, 401, 403, 413 -> throw AuthFailure(AuthFailureReason.KEY_UPLOAD_REFUSED)
        else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
    }

    /**
     * The change-password reply: 200 gives the new key version; 401 is bad credentials, whether
     * the old verifier was wrong or the session was refused; 409 is a refused change; 423 is a
     * locked name; 429 is rate limited; 400, 403 and 413 are states this phone cannot legitimately
     * cause, so each is a server error; any other status is a server error. A status from 400 to 499
     * is a refusal, so nothing changed. Any other failure, an unreadable 200 included, says that the
     * change may have gone through.
     */
    fun changePassword(reply: AuthHttpReply): Int = when (reply.status) {
        200 -> parsedChangePassword(reply)
        401 -> throw AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        409 -> throw AuthFailure(AuthFailureReason.PASSWORD_CHANGE_REFUSED)
        423 -> throw AuthFailure(AuthFailureReason.NAME_LOCKED)
        429 -> throw AuthFailure(AuthFailureReason.RATE_LIMITED, retryAfterSeconds(reply.headers))
        400 -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        403 -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        413 -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR, changeMayBeDone = reply.status !in 400..499)
    }

    /**
     * The complete-reset reply: 200 is the login-shaped success; 401 is the one fixed credential
     * refusal (unknown or malformed username, wrong, malformed, expired or used code, account
     * not waiting, or a refused key store); 429 is rate limited; 403, 400 and 413 are states
     * this phone cannot legitimately cause, so each is a server error; any other status is a
     * server error. There is no 423 here: the reset code is not the account name, so the
     * lockout never applies to this route.
     */
    fun completeReset(reply: AuthHttpReply): LoginResponse = when (reply.status) {
        200 -> parsedCompleteReset(reply)
        401 -> throw AuthFailure(AuthFailureReason.COMPLETE_RESET_REFUSED)
        429 -> throw AuthFailure(AuthFailureReason.RATE_LIMITED, retryAfterSeconds(reply.headers))
        400 -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        403 -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        413 -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
    }

    /** The session for a parsed login reply. A blank token or an unknown role is an unreadable reply. */
    fun session(username: String, login: LoginResponse): AuthSession {
        if (login.token.isBlank()) throw AuthFailure(AuthFailureReason.UNREADABLE_REPLY)
        val role = roleOf(login.role)
        return AuthSession(username, username, login.token, role, AccountRules.scopesFor(role), login.accountId)
    }

    /** The device list reply: 200 is decoded, 401 means the token was refused, any other status
     * is a server error. */
    fun devices(reply: AuthHttpReply): List<DeviceRow> =
        when (reply.status) {
            200 -> decodedDevices(reply)
            401 -> throw AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
            else -> throw AuthFailure(AuthFailureReason.SERVER_ERROR)
        }

    private fun decodedDevices(reply: AuthHttpReply): List<DeviceRow> =
        try {
            DeviceListDecoder.decode(text(reply))
        } catch (malformedList: AuthDecodeException) {
            throw AuthFailure(AuthFailureReason.UNREADABLE_REPLY)
        }

    private fun parsedSalt(reply: AuthHttpReply): SaltResponse =
        try {
            AuthDecoder.parseSalt(text(reply))
        } catch (malformedSalt: AuthDecodeException) {
            throw AuthFailure(AuthFailureReason.UNREADABLE_REPLY)
        }

    private fun parsedLogin(reply: AuthHttpReply): LoginResponse =
        try {
            AuthDecoder.parseLogin(text(reply))
        } catch (malformedLogin: AuthDecodeException) {
            val reason = if (malformedLogin.family == "ACCOUNT_ID_MISSING") {
                AuthFailureReason.ACCOUNT_ID_MISSING
            } else {
                AuthFailureReason.UNREADABLE_REPLY
            }
            throw AuthFailure(reason)
        }

    private fun parsedKeys(reply: AuthHttpReply): Int =
        try {
            AuthDecoder.parseKeysReply(text(reply))
        } catch (malformedKeys: AuthDecodeException) {
            throw AuthFailure(AuthFailureReason.UNREADABLE_REPLY)
        }

    private fun parsedChangePassword(reply: AuthHttpReply): Int =
        try {
            AuthDecoder.changePasswordReply(text(reply))
        } catch (malformedChange: AuthDecodeException) {
            throw AuthFailure(AuthFailureReason.UNREADABLE_REPLY, changeMayBeDone = true)
        }

    private fun parsedCompleteReset(reply: AuthHttpReply): LoginResponse =
        try {
            AuthDecoder.completeResetReply(text(reply))
        } catch (malformedReset: AuthDecodeException) {
            val reason = if (malformedReset.family == "ACCOUNT_ID_MISSING") {
                AuthFailureReason.ACCOUNT_ID_MISSING
            } else {
                AuthFailureReason.UNREADABLE_REPLY
            }
            throw AuthFailure(reason)
        }

    private fun roleOf(name: String): UserRole = when (name) {
        "admin" -> UserRole.ADMIN
        "user" -> UserRole.USER
        else -> throw AuthFailure(AuthFailureReason.UNREADABLE_REPLY)
    }

    private fun text(reply: AuthHttpReply): String = String(reply.body, Charsets.UTF_8)
}
