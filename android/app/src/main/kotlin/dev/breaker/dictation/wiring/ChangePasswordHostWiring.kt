package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.auth.client.WaitingCopiesFailure
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.ui.ChangePasswordControl

/**
 * The changer over the service: the server service's own change call. Any other service gets no changer, so no
 * change-password host is built where a change could not be sent. When the step before the change stops, the changer
 * asks once whether the server refuses the session: then it answers null, because only a new sign-in helps.
 */
internal fun changerOf(service: AuthService): PasswordChanger? {
    val server = service as? ServerAuthService ?: return null
    return object : PasswordChanger {
        override fun change(current: CharArray, replacement: CharArray): Int? =
            server.changePassword(current, replacement)

        override fun changeAccepting(current: CharArray, replacement: CharArray, acceptedLosses: Int): Int? =
            try {
                server.changePassword(current, replacement, acceptedLosses)
            } catch (stopped: WaitingCopiesFailure) {
                if (sessionIsRefused(server)) null else throw stopped
            }
    }
}

/** Whether the server refuses the stored session, or none is stored. No answer, or any other one, is no refusal. */
private fun sessionIsRefused(server: ServerAuthService): Boolean =
    try {
        server.devices() == null
    } catch (answer: AuthFailure) {
        answer.reason == AuthFailureReason.BAD_CREDENTIALS
    } catch (ignored: Exception) {
        false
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
 * A submit handler that runs [after] once behind [finish], on the background, when the change is done. A change that is
 * refused, held or failed runs neither. The answer on the screen is posted before both, so neither changes it.
 */
internal fun ChangePasswordSubmitHandler(
    changer: PasswordChanger,
    finish: () -> Unit,
    main: MainPost,
    background: Background,
    inFlight: ChangeInFlight,
    after: () -> Unit,
    lost: () -> Int,
): ChangePasswordSubmitHandler =
    ChangePasswordSubmitHandler(changer, { finish(); after() }, main, background, inFlight, lost = lost)

/** The one guard of the process: a change goes on while the activity that sent it is built again. */
private val changeInFlight = ChangeInFlight()

/**
 * The activity's one-line change-password mount: null when the root's service is not the server service. Otherwise
 * the submit handler runs the service's change call, then the rekey finish of the root and its step after a sign-in,
 * on the main looper and the one-shot background, and reads the service's count of lost agent results for the done
 * answer. That step sends the takes the server refused while the password changed. The host is returned over the
 * activity.
 */
internal fun mountChangePasswordHost(
    activity: android.app.Activity,
    root: BreakerCompositionRoot,
    openScreen: () -> Unit,
    closeToHome: () -> Unit,
): ChangePasswordHost? {
    val changer = changerOf(root.authService) ?: return null
    val server = root.authService as? ServerAuthService
    val handler = ChangePasswordSubmitHandler(changer, root.rekey.finish, MainLooperPost(), OneShotBackground(), changeInFlight, root.rekey::signedIn) {
        server?.lastLostResults ?: 0
    }
    return ChangePasswordHost(activity, root.settingsStore, handler, openScreen, closeToHome)
}
