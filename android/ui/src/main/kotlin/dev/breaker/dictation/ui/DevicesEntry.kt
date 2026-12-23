package dev.breaker.dictation.ui

import dev.breaker.dictation.ui.render.DevicesHostView
import dev.breaker.dictation.ui.screen.devices.DevicesIntentHandler
import dev.breaker.dictation.ui.theme.isNightMode
import dev.breaker.dictation.ui.theme.storedTheme

/*
 * The Devices screen's way in.
 *
 * The app owns the activity, the Settings row that opens the screen and the sign-outs themselves; this
 * module owns no window and no storage. The screen lists the devices the account is signed in on and
 * never builds a sentence the app gave it as text: the date text on each row arrives made.
 */

/**
 * One row of the Devices screen: a device the account is signed in on.
 *
 * @property id the server's id of the device; a sign-out names it.
 * @property name the device's name, or null when the server gave none; a null name is not drawn.
 * @property lastSeenText the date the device was last seen, already in the phone's date format.
 * @property thisPhone true for the row of this phone; that row has no Sign out button.
 * @property createdText the date of the device's sign-in, in the phone's date format, or null when there is no date to show.
 */
data class DeviceItem(val id: Long, val name: String?, val lastSeenText: String, val thisPhone: Boolean, val createdText: String? = null)

/** What the view from [createDevicesView] answers to the app. */
interface DevicesControl {
    /** Draws the screen again from the rows and the state it holds. */
    fun refresh()

    /** Replaces the rows with [items]; an empty list lists nothing. */
    fun showDevices(items: List<DeviceItem>)

    /** A sign-out is in flight: the screen shows the busy line. */
    fun busy()

    /** One device was signed out: the screen shows that line. */
    fun doneOne()

    /** Every other device was signed out: the screen shows that line. */
    fun doneOthers()

    /** The sign-out failed and [line] is shown; when [line] is null the screen shows no line. */
    fun failed(line: String?)
}

/**
 * Builds the Devices screen as a view for [context].
 *
 * The screen shows one row per device, a Sign out button on every row but this phone's, the button that
 * signs out every other device when another row exists, the hint and the state line. A tap calls
 * [onSignOut] once with the device's id, or [onSignOutOthers] once; while a sign-out is in flight every
 * tap is ignored.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the shared store, through which this screen reads its stored theme.
 * @param onSignOut asks the app to sign out the device with that id.
 * @param onSignOutOthers asks the app to sign out every other device.
 * @return a view that shows the Devices screen and answers [DevicesControl].
 */
fun createDevicesView(context: android.content.Context, settings: dev.breaker.dictation.core.port.SettingsStore, onSignOut: (id: Long) -> Unit, onSignOutOthers: () -> Unit): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    val handler = DevicesIntentHandler(onSignOut, onSignOutOthers)
    return DevicesHostView(context, theme, handler)
}
