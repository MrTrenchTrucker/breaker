package dev.breaker.dictation.auth.client

import dev.breaker.shared.api.LoginResponse
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * The account notices a login, a register or a completed reset names: when the account was reset
 * and when its keys last changed. The module publishes the two dates as epoch milliseconds and
 * never composes the words; the wording belongs to the app and the project owner. A date the
 * server sent in a form this device cannot read is reported as null for that date, and the login
 * completes regardless, so a bad date is never a failed login.
 */
data class AccountNotices(
    val resetAtMillis: Long?,
    val rekeyedAtMillis: Long?,
) {
    companion object {
        /** No notices to show: the server named no readable date for either event. */
        val NONE = AccountNotices(null, null)

        /** Reads the two dates off a login reply; each is epoch milliseconds or null when unreadable. */
        fun of(reply: LoginResponse): AccountNotices =
            AccountNotices(timeOf(reply.resetAt), timeOf(reply.rekeyedAt))

        /**
         * Epoch milliseconds for an ISO-8601 instant, or null when the text is absent, blank or
         * not a date this device can read. The login never fails on a date it cannot read.
         */
        fun timeOf(text: String?): Long? =
            if (text.isNullOrBlank()) {
                null
            } else {
                try {
                    Instant.parse(text).toEpochMilli()
                } catch (unreadable: DateTimeParseException) {
                    null
                } catch (outOfRange: ArithmeticException) {
                    // A year far outside any real date parses but does not fit in epoch milliseconds.
                    null
                }
            }
    }
}
