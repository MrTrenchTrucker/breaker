package dev.breaker.dictation.auth.client

/** Why an account call failed. Each reason has one fixed sentence, and no sentence carries any input. */
enum class AuthFailureReason {
    BAD_CREDENTIALS,
    BAD_USERNAME,
    NO_SUCH_ACCOUNT,
    USERNAME_TAKEN,
    WEAK_PASSWORD,
    SERVER_UNREACHABLE,
    SERVER_ERROR,
    UNREADABLE_REPLY,
    BAD_SERVER_ADDRESS,
    RATE_LIMITED,
    NAME_LOCKED,
    KEYS_UNREADABLE,
    PUBLIC_KEY_MISMATCH,
    KEY_UPLOAD_REFUSED,
    KEY_STORE_FAILED,
    REGISTRATION_CLOSED,
    KEY_VERSION_REGRESSED,
    ACCOUNT_ID_MISSING,
    PASSWORD_CHANGE_REFUSED,
    COMPLETE_RESET_REFUSED,
}

/** The sentence of a password change whose request went out and whose end this phone does not know. */
private const val CHANGE_MAY_BE_DONE: String =
    "The change may have gone through. Sign out, then sign in with the new password. If that is refused, use the old one."

/**
 * A refused or failed account call. The message is the fixed sentence for its reason, and no
 * sentence carries any input. With [changeMayBeDone] the message is the one sentence for a password
 * change that the server may have made, whatever the reason.
 * [retryAfterSeconds] is the Retry-After value the server asked the
 * client to honor, in seconds, or null when the server did not ask for a wait. It is never inside
 * [message]. A key-derivation refusal is never wrapped in this type; it passes through unchanged.
 */
class AuthFailure(
    val reason: AuthFailureReason,
    val retryAfterSeconds: Int? = null,
    changeMayBeDone: Boolean = false,
) : RuntimeException(if (changeMayBeDone) CHANGE_MAY_BE_DONE else sentenceFor(reason))

private fun sentenceFor(reason: AuthFailureReason): String = when (reason) {
    AuthFailureReason.BAD_CREDENTIALS -> "The username or password was not accepted."
    AuthFailureReason.BAD_USERNAME -> "A username may use only letters, digits, dots, hyphens and underscores, up to 64 characters."
    AuthFailureReason.NO_SUCH_ACCOUNT -> "No account with that username exists."
    AuthFailureReason.USERNAME_TAKEN -> "That username is already taken."
    AuthFailureReason.WEAK_PASSWORD -> "The password is too short."
    AuthFailureReason.SERVER_UNREACHABLE -> "The server could not be reached."
    AuthFailureReason.SERVER_ERROR -> "The server could not complete the request."
    AuthFailureReason.UNREADABLE_REPLY -> "The server's reply could not be read."
    AuthFailureReason.BAD_SERVER_ADDRESS -> "The server address must start with http:// or https://."
    AuthFailureReason.RATE_LIMITED -> "Too many requests. Try again later."
    AuthFailureReason.NAME_LOCKED -> "Too many wrong tries. Try again later."
    AuthFailureReason.KEYS_UNREADABLE -> "The account keys could not be opened."
    AuthFailureReason.PUBLIC_KEY_MISMATCH -> "The stored account key does not match its public key."
    AuthFailureReason.KEY_UPLOAD_REFUSED -> "The account keys could not be set up."
    AuthFailureReason.KEY_STORE_FAILED -> "The account keys could not be stored on this phone."
    AuthFailureReason.REGISTRATION_CLOSED -> "Registration is closed."
    AuthFailureReason.KEY_VERSION_REGRESSED ->
        "This phone holds newer account keys than the server. Ask the server's owner to check the account."
    AuthFailureReason.ACCOUNT_ID_MISSING ->
        "The server did not say which account this sign-in belongs to."
    AuthFailureReason.PASSWORD_CHANGE_REFUSED ->
        "The password change was refused."
    AuthFailureReason.COMPLETE_RESET_REFUSED ->
        "The reset was refused."
}
