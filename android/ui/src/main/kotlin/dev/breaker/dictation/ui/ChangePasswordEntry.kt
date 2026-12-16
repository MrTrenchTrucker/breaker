package dev.breaker.dictation.ui

import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.render.ChangePasswordHostView
import dev.breaker.dictation.ui.screen.changepassword.ChangePasswordIntentHandler
import dev.breaker.dictation.ui.theme.isNightMode
import dev.breaker.dictation.ui.theme.storedTheme

/*
 * The change password screen's way in.
 *
 * The app owns the activity, the settings row that opens the screen and the change itself; this module
 * owns no window and no storage. The screen has three masked boxes and wipes them at every submit and
 * when the change is done, so no typed password stays on the screen after the answer.
 */

/**
 * Builds the change password screen as a view for [context].
 *
 * The screen shows three masked boxes (the current password, the new password and the new password
 * again), the state line and the submit control. When the user submits, the two new passwords must be
 * the same; then the app is asked once with the current and the new password, each as an array it owns
 * and must zero. The view never keeps a copy of what was typed.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the shared store, through which this screen reads its stored theme.
 * @param onSubmit asks the app to change the password; it owns both arrays and must zero them.
 * @return a view that shows the change password screen and answers [ChangePasswordControl].
 */
fun createChangePasswordView(
    context: android.content.Context,
    settings: SettingsStore,
    onSubmit: (current: CharArray, replacement: CharArray) -> Unit,
): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    val handler = ChangePasswordIntentHandler(onSubmit)
    return ChangePasswordHostView(context, theme, handler)
}

/** What the view from [createChangePasswordView] answers to the app. */
interface ChangePasswordControl {
    /** Re-reads the screen's current state and draws it again. */
    fun refresh()

    /** The change is in flight: the screen shows the busy line. */
    fun busy()

    /** The change was refused for now (a held key, a reset waiting to be completed, an account with no keys, or a key version that moved): the screen shows the held line. */
    fun held()

    /** The change is done: the screen shows the done line and the three boxes are wiped. */
    fun done()

    /** The server did not accept the current password: the screen shows that line. */
    fun wrongCurrent()

    /** There is no session to change the password with: the screen shows the sign-in line. */
    fun signInAgain()

    /** The change failed and [line] is shown; when [line] is null the screen goes back to idle with no line. */
    fun failed(line: String?)
}
