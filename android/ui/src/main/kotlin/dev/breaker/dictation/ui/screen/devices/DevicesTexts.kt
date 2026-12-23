package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.DeviceItem

/*
 * The fixed words of the Devices screen. The screen shows these and no other sentence of its own. A
 * failed sign-out shows the module's own sentence instead, and the date text on a row arrives already
 * made by the app.
 */

internal object DevicesTexts {

    /** The screen title, and the text of the Settings row that opens the screen. */
    const val TITLE = "Devices"

    /** The words before the date text on each row. */
    const val LAST_SEEN_PREFIX = "Last seen "

    /** The words before the created date text on a row that has one. */
    const val CREATED_PREFIX = "Signed in on "

    /** The words on the row of this phone. */
    const val THIS_PHONE = "This phone"

    /** The text of the button on another device's row that signs that device out. */
    const val SIGN_OUT = "Sign out"

    /** The text of the one button under the list that signs out every other device. */
    const val SIGN_OUT_OTHERS = "Sign out all other devices"

    /** The line shown while a sign-out is in flight. */
    const val BUSY = "Signing out."

    /** The line shown when one device was signed out. */
    const val DONE_ONE = "That device is signed out."

    /** The line shown when every other device was signed out. */
    const val DONE_OTHERS = "Your other devices are signed out."

    /** The hint under the list. */
    const val HINT = "A device you sign out keeps what it already stored on it. Changing your password also signs out your other devices."

    /** The line shown when this phone is the only device signed in. */
    const val EMPTY = "No other device is signed in."
}

/** The created line of [item]: the created words and its date text, or null when the row has no created text. */
internal fun createdLineOf(item: DeviceItem): String? =
    item.createdText?.takeIf { it.isNotEmpty() }?.let { DevicesTexts.CREATED_PREFIX + it }
