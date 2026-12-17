package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.ui.DevicesControl

/** The device list over the service: the server service's own list call; any other service gets none. */
internal fun sourceOf(service: AuthService): DevicesSource? {
    val server = service as? ServerAuthService ?: return null
    return DevicesSource { server.devices() }
}

/** The sign-out calls over the service: the server service's own calls; any other service gets none. */
internal fun actionsOf(service: AuthService): DevicesActions? {
    val server = service as? ServerAuthService ?: return null
    return DevicesActions(
        signOutDevice = { id -> server.signOutDevice(id) },
        signOutOthers = { server.signOutOthers() },
    )
}

/**
 * The app-side devices host: it shows the devices view on request, and the open and the close are the activity's own
 * functions held as references, as the change-password host holds them. It holds the control the handler answers.
 * Main-side only.
 */
internal class DevicesHost(
    private val activity: android.app.Activity,
    private val settings: SettingsStore,
    private val handler: DevicesHandler,
    private val openScreen: () -> Unit,
    private val closeToHome: () -> Unit,
) {
    /** Runs the held open, builds the devices view and shows it in place of the home, then lists the devices. */
    fun open() {
        openScreen()
        val view = dev.breaker.dictation.ui.createDevicesView(activity, settings, handler::signOut, handler::signOutOthers)
        handler.control = view as DevicesControl
        activity.setContentView(view)
        applyInsets(view)
        handler.load()
    }

    /** Clears the held control and returns to the home through the activity's settings close. */
    fun close() {
        if (handler.control == null) return
        handler.control = null
        closeToHome()
    }
}

/**
 * The activity's one-line devices mount: null when the root's service is not the server service. Otherwise the handler
 * runs the list and the sign-out calls on the one-shot background, answers on the main looper, and the host is returned
 * over the activity.
 */
internal fun mountDevicesHost(
    activity: android.app.Activity,
    root: BreakerCompositionRoot,
    openScreen: () -> Unit,
    closeToHome: () -> Unit,
): DevicesHost? {
    val source = sourceOf(root.authService) ?: return null
    val actions = actionsOf(root.authService) ?: return null
    val handler = DevicesHandler(source, actions, ::localDateText, MainLooperPost(), OneShotBackground())
    return DevicesHost(activity, root.settingsStore, handler, openScreen, closeToHome)
}
