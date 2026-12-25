package dev.breaker.dictation.wiring

import android.app.Activity
import android.os.Build
import android.view.View
import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.core.port.UpdateChecker
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.settings.ModelCatalog
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.ModelSource
import dev.breaker.dictation.stt.ondevice.newerOnServer
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.dictation.ui.createAboutView
import dev.breaker.dictation.ui.createHowItWorksView

/**
 * The wiring for the How it works and About screens.
 *
 * It shows either screen as the activity's content view, replacing whatever the
 * host was showing. Back from a screen is routed through this class: it clears
 * the shown flag and returns the host to Home, so closing a screen and closing
 * the activity are the same gesture.
 *
 * On API 33 and later it registers a back callback while a screen is shown and
 * unregisters it when the screen closes.
 */
internal class InfoScreensWiring(
    private val activity: Activity,
    private val settings: SettingsStore,
    private val homeView: () -> View?,
    private val onReturnHome: () -> Unit,
    private val aboutBackground: Background,
    private val aboutMain: MainPost,
    private val aboutChecker: () -> UpdateChecker,
    private val aboutIsAdmin: () -> Boolean,
    private val aboutInstallAnswers: InstallAnswerRelay,
    private val aboutInstalledBuild: () -> InstalledBuild?,
    private val aboutHeldRelease: () -> ReleaseInfo?,
    private val aboutServer: (AboutControl) -> AboutServerWiring,
    private val aboutModels: (AboutControl) -> AboutModelRows,
) {
    private var aboutRows: AboutControlWiring? = null
    private var aboutServerRows: AboutServerWiring? = null
    private var aboutModelRows: AboutModelRows? = null
    private var howItWorksShown: Boolean = false
    private var aboutShown: Boolean = false
    private var backCallback: android.window.OnBackInvokedCallback? = null

    /** Shows the How it works screen, or does nothing when it is already shown. */
    fun openHowItWorks() {
        if (howItWorksShown) return
        howItWorksShown = true
        val view = createHowItWorksView(activity, settings)
        activity.setContentView(view)
        applyInsets(view)
        registerBack()
    }

    /** Shows the About screen, or does nothing when it is already shown. */
    fun openAbout() {
        if (aboutShown) return
        aboutShown = true
        val build = aboutInstalledBuild()
        val view = createAboutView(activity, settings, ModelCatalog.all().mapNotNull { it.notice }, build?.name, build?.code)
        (view as? AboutControl)?.let { control ->
            val models = aboutModels(control).also { it.attach() }
            aboutModelRows = models
            aboutRows = AboutControlWiring(control, aboutBackground, aboutMain, aboutChecker, aboutIsAdmin, aboutInstallAnswers, aboutHeldRelease)
                .also { it.afterCheck = models::ask }
                .also { it.bind() }
            aboutServerRows = aboutServer(control).also { it.open() }
        }
        activity.setContentView(view)
        applyInsets(view)
        registerBack()
    }

    /** Called when an info screen is closed by Back. Returns to Home. */
    fun closeInfo() {
        howItWorksShown = false
        aboutShown = false
        aboutRows?.release()
        aboutRows = null
        aboutServerRows?.release()
        aboutServerRows = null
        aboutModelRows?.release()
        aboutModelRows = null
        unregisterBack()
        onReturnHome()
    }

    /** Whether either info screen is shown, so the activity's back knows to route here. */
    fun isInfoShown(): Boolean = howItWorksShown || aboutShown

    private fun registerBack() {
        if (backCallback != null) return
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback {
                closeInfo()
            }
            backCallback = callback
            activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
    }

    private fun unregisterBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }

    private fun applyInsets(view: View) {
        dev.breaker.dictation.wiring.applyInsets(view)
    }
}

internal fun infoScreensFor(
    activity: Activity,
    app: BreakerApp,
    homeView: () -> View?,
    onReturnHome: () -> Unit,
): InfoScreensWiring = InfoScreensWiring(
    activity, app.settingsStore, homeView, onReturnHome,
    OneShotBackground("breaker-about-check"), MainLooperPost(),
    { AppUpdater.updater(app).checker },
    { appIsAdmin(app.compositionRoot.addressedSession) },
    AppUpdater.installAnswers,
    { AppUpdater.installedBuild(app) },
    { AppUpdater.updater(app).heldOffer() },
    { control -> aboutServerFor(app, control) },
    { control -> aboutModelsFor(app, control) },
)

private fun aboutModelsFor(app: BreakerApp, control: AboutControl): AboutModelRows {
    val root = app.compositionRoot
    val source = ModelSource { originOf(root.serverUrl()) }
    return AboutModelRows(
        control, MainLooperPost(),
        installed = { comparableModels(root.settingsStore.load().modelSize, root.modelStore::installedDigest) },
        newer = { entry, digest -> source.newerOnServer(entry, digest) },
        update = { id, onFinished ->
            if (id == KEYWORD_MODEL_ID) app.tileHost.phrases.download(onFinished) else app.tileHost.requestDownload(id, onFinished)
        },
        forget = app.tileHost.modelSources::forget,
    )
}

private fun aboutServerFor(app: BreakerApp, control: AboutControl): AboutServerWiring {
    val root = app.compositionRoot
    val versionAsk = ServerVersionAsk(JdkHttpTransport(root.serverUrl), root.addressedSession)
    return AboutServerWiring(
        control, OneShotBackground("breaker-about-server"), MainLooperPost(), root.serverAddressStatus,
        { app.settingsStore.load().serverAddressList().firstOrNull().orEmpty() },
        { root.probe.measureEntries() },
        versionAsk::ask,
    )
}
