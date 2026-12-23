package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.ui.CompleteResetControl

/**
 * The completer over the service: the server service's own reset call. Any other service gets no completer, so no
 * reset host is built where a reset could not be sent.
 */
internal fun completerOf(service: AuthService): ResetCompleter? {
    val server = service as? ServerAuthService ?: return null
    return ResetCompleter { username, resetCode, replacement -> server.completeReset(username, resetCode, replacement) }
}

/** The root's reset call with the root's after-sign-in step behind it; null where [completerOf] gives none. */
internal fun signInResetOf(root: BreakerCompositionRoot): ResetCompleter? =
    completerOf(root.authService)?.let { finishingReset(it, root.rekey::signedIn) }

/**
 * The app-side reset host: it shows the reset view on request, over the activity, in place of the sign-in view. It
 * holds the control the submit handler answers. [closeToHome] is the activity's settings close, the way back to the
 * home. Main-thread only.
 */
internal class ResetHost(
    private val activity: android.app.Activity,
    private val settings: SettingsStore,
    private val handler: ResetSubmitHandler,
    private val closeToHome: () -> Unit,
) {
    /** Builds the reset view and shows it in place of the sign-in view. */
    fun open() {
        val view = dev.breaker.dictation.ui.createCompleteResetView(activity, settings, handler::submit)
        handler.control = view as CompleteResetControl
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
 * The activity's reset mount: null when the root's service is not the server service. Otherwise the submit handler
 * runs the service's reset call on the main looper and the one-shot background, and the host is returned over the
 * activity.
 */
internal fun resetHostOf(activity: android.app.Activity, root: BreakerCompositionRoot, closeToHome: () -> Unit): ResetHost? {
    val completer = signInResetOf(root) ?: return null
    val handler = ResetSubmitHandler(completer, root.sessionLive, MainLooperPost(), OneShotBackground())
    return ResetHost(activity, root.settingsStore, handler, closeToHome)
}
