package dev.breaker.dictation.ui

/**
 * The change-password row the settings view answers.
 *
 * The settings view draws the row only while [onChangePassword] is not null and the session is live,
 * and a tap on the row calls it. The app sets the callback after it has built the view. Null, the
 * default, means no row, and a tap does nothing.
 */
interface ChangePasswordRow {
    var onChangePassword: (() -> Unit)?
}
