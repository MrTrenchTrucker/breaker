package dev.breaker.dictation.ui

import dev.breaker.dictation.ui.render.CompleteResetHostView
import dev.breaker.dictation.ui.screen.completereset.CompleteResetIntentHandler
import dev.breaker.dictation.ui.theme.isNightMode
import dev.breaker.dictation.ui.theme.storedTheme

/*
 * The complete a reset screen's way in.
 *
 * The app owns the activity, the switch on the sign-in screen that opens this screen and the reset
 * itself; this module owns no window and no storage. The screen has a user name box, three password
 * boxes (the reset code, the new password and the new password again) and the state line. The three
 * password boxes are wiped at every submit and when the reset is done.
 */

/**
 * Builds the complete a reset screen as a view for [context].
 *
 * When the user submits, the two new passwords must be the same; then the app is asked once with the
 * user name, the reset code and the new password, each as an array it owns and must zero. The view
 * never keeps a copy of what was typed.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the shared store, through which this screen reads its stored theme.
 * @param onSubmit asks the app to complete the reset; it owns both arrays and must zero them.
 * @return a view that shows the complete a reset screen and answers [CompleteResetControl].
 */
fun createCompleteResetView(context: android.content.Context, settings: dev.breaker.dictation.core.port.SettingsStore, onSubmit: (username: String, resetCode: CharArray, replacement: CharArray) -> Unit): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    val handler = CompleteResetIntentHandler(onSubmit)
    return CompleteResetHostView(context, theme, handler)
}

/** What the view from [createCompleteResetView] answers to the app. */
interface CompleteResetControl {
    /** Re-reads the screen's current state and draws it again. */
    fun refresh()

    /** The reset is in flight: the screen shows the busy line. */
    fun busy()

    /** The reset is done: the screen shows the done line and the password boxes are wiped. */
    fun done()

    /** The reset failed and [line] is shown; when [line] is null the screen goes back to idle with no line. */
    fun failed(line: String?)
}
