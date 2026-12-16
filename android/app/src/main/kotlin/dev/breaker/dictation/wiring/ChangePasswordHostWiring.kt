package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.ui.ChangePasswordControl

/**
 * The changer over the service: the server service's own change call. Any other service gets no changer, so no
 * change-password host is built where a change could not be sent.
 */
internal fun changerOf(service: AuthService): PasswordChanger? {
    val server = service as? ServerAuthService ?: return null
    return PasswordChanger { current, replacement -> server.changePassword(current, replacement) }
}

/**
 * The app-side change-password host: it shows the change-password view on request, and the open and the close are
 * the activity's own functions held as references, as the sign-in host holds them. It holds the control the submit
 * handler answers. Main-thread only.
 */
internal class ChangePasswordHost(
    private val activity: android.app.Activity,
    private val settings: SettingsStore,
    private val handler: ChangePasswordSubmitHandler,
    private val openScreen: () -> Unit,
    private val closeToHome: () -> Unit,
) {
    /** Runs the held open, then builds the change-password view and shows it in place of the home. */
    fun open() {
        openScreen()
        val view = dev.breaker.dictation.ui.createChangePasswordView(activity, settings, handler::submit)
        handler.control = view as ChangePasswordControl
        activity.setContentView(view)
        applyInsets(view)
    }

    /** Clears the held control and returns to the home through the activity's settings close. */
    fun close() {
        if (handler.control == null) return
        handler.control = null
        closeToHome()
    }
}

/**
 * The activity's one-line change-password mount: null when the root's service is not the server service. Otherwise
 * the submit handler runs the service's change call, then the rekey finish of the root, on the main looper and the
 * one-shot background, and the host is returned over the activity.
 */
internal fun mountChangePasswordHost(
    activity: android.app.Activity,
    root: BreakerCompositionRoot,
    openScreen: () -> Unit,
    closeToHome: () -> Unit,
): ChangePasswordHost? {
    val changer = changerOf(root.authService) ?: return null
    val handler = ChangePasswordSubmitHandler(changer, root.rekey.finish, MainLooperPost(), OneShotBackground())
    return ChangePasswordHost(activity, root.settingsStore, handler, openScreen, closeToHome)
}
