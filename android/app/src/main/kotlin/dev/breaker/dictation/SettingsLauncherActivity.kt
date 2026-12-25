package dev.breaker.dictation
import android.annotation.SuppressLint
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.addHomeLevelSink
import dev.breaker.dictation.host.buildHomeEntry
import dev.breaker.dictation.host.buildSettingsColumn
import dev.breaker.dictation.host.buildSettingsRebuilt
import dev.breaker.dictation.host.createHomeMic
import dev.breaker.dictation.host.downloadControlOf
import dev.breaker.dictation.host.firstRunDownloadById
import dev.breaker.dictation.host.redrawSettingsAfterProbe
import dev.breaker.dictation.host.selectedModelMb
import dev.breaker.dictation.service.NotificationRoute
import dev.breaker.dictation.wiring.ACCESSIBILITY_SERVICE_COMPONENT
import dev.breaker.dictation.wiring.accountNoticeHomeOf
import dev.breaker.dictation.wiring.FirstRunDoneStore
import dev.breaker.dictation.wiring.FirstRunGate
import dev.breaker.dictation.wiring.HomeTakeWiring
import dev.breaker.dictation.wiring.SignInHost
import dev.breaker.dictation.wiring.mountSignInHost
import dev.breaker.dictation.wiring.mountChangePasswordHost
import dev.breaker.dictation.wiring.mountDevicesHost
import dev.breaker.dictation.wiring.onFinishResultFor
import dev.breaker.dictation.wiring.IconLaunchOnce
import dev.breaker.dictation.wiring.InfoScreensWiring
import dev.breaker.dictation.wiring.ModelDownloadNotice
import dev.breaker.dictation.wiring.ModelSentences
import dev.breaker.dictation.wiring.StoreModelReady
import dev.breaker.dictation.wiring.TakePortAdapter
import dev.breaker.dictation.wiring.appTakenClipboard
import dev.breaker.dictation.wiring.applyInsets
import dev.breaker.dictation.wiring.paintWindowBackground
import dev.breaker.dictation.wiring.isIconLaunch
import dev.breaker.dictation.wiring.swapInColumn
import java.io.File
class SettingsLauncherActivity : android.app.Activity(), ModelDownloadNotice {
    private lateinit var settingsColumn: LinearLayout
    private lateinit var settingsScroll: ScrollView
    private var homeView: android.view.View? = null
    private var historyShown: Boolean = false
    private var settingsShown: Boolean = false
    private var firstRunShown: Boolean = false
    private var firstRunView: android.view.View? = null
    private var backCallback: android.window.OnBackInvokedCallback? = null
    private var homeLevelSink: dev.breaker.dictation.wiring.LevelSink? = null
    private var switchListener: ((Boolean) -> Unit)? = null
    private var downloadSentence: String? = null
    private var pendingRefusal: String? = null
    private lateinit var iconLaunch: IconLaunchOnce
    private lateinit var takeWiring: HomeTakeWiring
    private lateinit var homeRebuilt: dev.breaker.dictation.wiring.Rebuilt<android.view.View>
    private lateinit var settingsRebuilt: dev.breaker.dictation.wiring.Rebuilt<android.view.View>
    private lateinit var infoScreens: InfoScreensWiring
    private lateinit var training: dev.breaker.dictation.wiring.TrainingScreens
    private lateinit var settingsView: android.view.View
    private lateinit var signInStart: dev.breaker.dictation.host.SignInStart
    private lateinit var signInHost: SignInHost
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        iconLaunch = IconLaunchOnce(savedInstanceState?.getBoolean(ICON_LAUNCH_DONE_KEY, false) ?: false)
        val app = applicationContext as BreakerApp
        paintWindowBackground(this, dev.breaker.dictation.wiring.themeModeOrDefault(app.settingsStore, dev.breaker.dictation.core.model.ThemeMode.SYSTEM))
        settingsView = android.view.View(this)
        val modelReady = StoreModelReady(app.compositionRoot.modelStore) { app.settingsStore.load().modelSize }
        val firstRunDone = FirstRunDoneStore(File(app.filesDir, FirstRunDoneStore.FILE_NAME))
        when (FirstRunGate.decide(firstRunDone.isDone(), modelReady.isReady())) {
            FirstRunGate.Decision.FIRST_RUN -> { showFirstRun(app, modelReady, firstRunDone); return }
            FirstRunGate.Decision.MARK_DONE_QUIETLY -> firstRunDone.markDone()
            FirstRunGate.Decision.NORMAL -> Unit
        }
        takeWiring = HomeTakeWiring(
            take = { TakePortAdapter(app.compositionRoot.dictation.runner) },
            history = { app.historyStore },
            clipboard = appTakenClipboard(this),
            switch = app.armedSwitch,
            owner = app.tileHost.takeOwner, busy = app.tileHost.micBusy,
            background = app.tileHost.takeWorker,
            main = MainLooperPost(),
            modelReady = { modelReady.isReady() }, refusal = { app.tileHost.recordReady.refusal() },
            onFinishResult = { result ->
                onFinishResultFor(app.compositionRoot.sessionLive, result) },
            phrase = app.phraseHandler, keptOffer = app.tileHost.keptOffer,
        )
        val mic = createHomeMic(this, takeWiring)
        homeRebuilt = buildHomeEntry(
            this, app, takeWiring, modelReady, mic,
            onHistory = { openHistory() },
            onSettings = { openSettings() },
            onHowItWorks = { openHowItWorks() },
            onAbout = { openAbout() },
            onSignIn = { openSignIn() },
            homeView = { homeView },
        )
        val home = homeRebuilt.current
        homeView = home
        signInHost = mountSignInHost(this, app.compositionRoot, ::openSettings, ::closeSettings)
        homeLevelSink = addHomeLevelSink(
            takeWiring,
            app.tileHost,
            MainLooperPost(),
            { app.compositionRoot.dictation.runner.sessionState == DictationState.RECORDING },
        )
        switchListener = takeWiring.switchListener
        infoScreens = dev.breaker.dictation.wiring.infoScreensFor(this, app, { homeView }) { setContentView(homeView); applyInsets(homeView!!) }
        takeWiring.attach(home as dev.breaker.dictation.ui.HomeControl)
        setContentView(home)
        applyInsets(home)
        training = dev.breaker.dictation.wiring.TrainingScreens(this, app) { settingsRebuilt.again().also { settingsView = swapInColumn(settingsColumn, settingsView, it) }; settingsScroll }
        val changePassword = mountChangePasswordHost(this, app.compositionRoot, ::openSettings, ::closeSettings)
        val devices = mountDevicesHost(this, app.compositionRoot, ::openSettings, ::closeSettings)
        settingsRebuilt = buildSettingsRebuilt(this, app, modelReady, downloadLine = { downloadSentence }, onSignIn = { openSignIn() }, onOpenTraining = { training.open() }, onChangePassword = changePassword?.let { host -> { host.open() } }, onDevices = devices?.let { host -> { host.open() } }, onAddressSaved = { if (this::signInStart.isInitialized) (signInStart.view as dev.breaker.dictation.ui.SignInStartControl).refresh() }, onAddressProbed = { if (settingsShown && !isFinishing) downloadControlOf(false, firstRunView, settingsView)?.refresh() })
        settingsView = settingsRebuilt.current
        val parts = buildSettingsColumn(this, app, settingsView) { downloadControlOf(false, firstRunView, settingsView)?.refresh() }
        settingsColumn = parts.column
        settingsScroll = parts.scroll
        signInStart = parts.signInStart
        if (intent?.getStringExtra(NotificationRoute.EXTRA_ROUTE) == NotificationRoute.ROUTE_MODEL) {
            openSettings()
            (settingsView as? dev.breaker.dictation.ui.DownloadControl)?.focusDownload()
        }
        if (savedInstanceState == null && intent?.getStringExtra(NotificationRoute.EXTRA_ROUTE) == NotificationRoute.ROUTE_ABOUT) {
            infoScreens.openAbout()
        }
        if (savedInstanceState == null && NotificationRoute.opensHistory(intent?.getStringExtra(NotificationRoute.EXTRA_ROUTE))) {
            openHistory()
        }
    }
    private fun showFirstRun(app: BreakerApp, modelReady: StoreModelReady, done: FirstRunDoneStore) {
        val view = dev.breaker.dictation.ui.createFirstRunView(
            this,
            ACCESSIBILITY_SERVICE_COMPONENT,
            modelReady = modelReady::isReady,
            downloadLine = { downloadSentence },
            modelDownloadMb = { selectedModelMb(app) },
            onDownloadModel = app.tileHost::requestDownload,
            settings = app.settingsStore,
            onFinished = { done.markDone(); recreate() },
            offeredModels = { dev.breaker.dictation.wiring.offeredSpeechModels() },
            modelReadyFor = { id -> modelReady.isReadyFor(id) },
            onDownloadModelId = firstRunDownloadById(app), onLater = { done.markDone(); recreate() },
        ).also { dev.breaker.dictation.wiring.showModelSourceOn(app, it) }
        firstRunView = view
        firstRunShown = true
        setContentView(view)
        applyInsets(view)
    }
    override fun onStart() {
        super.onStart()
        val app = applicationContext as BreakerApp
        val launch = intent
        iconLaunch.onStart(
            isIconLaunch(launch?.action, launch?.categories.orEmpty(), launch?.getStringExtra(NotificationRoute.EXTRA_ROUTE)),
            { app.armedSwitch.switchOn() },
            { app.armedSwitch.armAtStart() },
            { sentence -> pendingRefusal = sentence },
        )
        app.tileHost.onLauncherVisible()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ICON_LAUNCH_DONE_KEY, iconLaunch.isDone)
    }
    override fun onResume() {
        super.onResume()
        val app = applicationContext as BreakerApp
        app.tileHost.setDownloadListener(this)
        app.tileHost.setDeleteListener(dev.breaker.dictation.host.redrawOnDelete { settingsView as? dev.breaker.dictation.ui.DownloadControl })
        app.serviceStatusHome().onResume(homeView as? dev.breaker.dictation.ui.HomeControl)
        accountNoticeHomeOf(app.compositionRoot).onResume(homeView as? dev.breaker.dictation.ui.HomeControl)
        when {
            firstRunShown -> downloadControlOf(true, firstRunView, settingsView)?.refresh()
            settingsShown -> downloadControlOf(false, firstRunView, settingsView)?.refresh()
            else -> (homeView as? dev.breaker.dictation.ui.HomeControl)?.refresh()
        }
        val refusal = pendingRefusal ?: app.refusalHold.take()
        if (refusal != null) {
            pendingRefusal = null
            (homeView as? dev.breaker.dictation.ui.HomeControl)?.showLine(refusal)
        }
        if (this::signInStart.isInitialized) { (signInStart.view as dev.breaker.dictation.ui.SignInStartControl).refresh(); signInStart.screen.onResume(app.compositionRoot.signInReturnStore.take()) }
        if (settingsShown) redrawSettingsAfterProbe(app, { !isFinishing && settingsShown }) { downloadControlOf(false, firstRunView, settingsView)?.refresh() }
    }
    override fun onPause() {
        super.onPause()
        val app = applicationContext as BreakerApp
        app.tileHost.setDownloadListener(null)
        app.tileHost.setDeleteListener(null)
        app.serviceStatusHome().onPause()
    }
    override fun onDestroy() {
        homeLevelSink?.let { (applicationContext as BreakerApp).tileHost.removeHomeLevelSink(it) }
        homeLevelSink = null
        switchListener?.let { takeWiring.unwatchSwitch(it) }
        super.onDestroy()
    }
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        when {
            this::infoScreens.isInitialized && infoScreens.isInfoShown() -> infoScreens.closeInfo()
            this::training.isInitialized && training.isShown() -> training.back()
            historyShown -> closeHistory()
            settingsShown -> closeSettings()
            else -> if ((homeView as? dev.breaker.dictation.ui.HomeControl)?.closeMenu() != true) super.onBackPressed()
        }
    }
    private fun openHistory() {
        if (historyShown) return
        historyShown = true
        val app = applicationContext as BreakerApp
        val historyView = dev.breaker.dictation.ui.createHistoryView(this, app.historyStore, app.settingsStore, app.olderHistory)
        setContentView(historyView)
        applyInsets(historyView)
        registerBack(); app.syncWorker.onStart()
    }
    private fun closeHistory() {
        if (!historyShown) return
        historyShown = false
        if (settingsShown) {
            setContentView(settingsScroll)
            applyInsets(settingsScroll)
        } else {
            unregisterBack()
            setContentView(homeView)
            applyInsets(homeView!!)
        }
    }
    private fun openSettings() {
        if (settingsShown) return
        settingsShown = true
        setContentView(settingsScroll)
        applyInsets(settingsScroll)
        registerBack(); redrawSettingsAfterProbe(applicationContext as BreakerApp, { !isFinishing && settingsShown }) { downloadControlOf(false, firstRunView, settingsView)?.refresh() }
    }
    private fun closeSettings() {
        if (!settingsShown) return
        settingsShown = false
        if (!historyShown) unregisterBack()
        homeView = homeRebuilt.again()
        takeWiring.attach(homeView as dev.breaker.dictation.ui.HomeControl)
        settingsView = swapInColumn(settingsColumn, settingsView, settingsRebuilt.again())
        setContentView(homeView)
        applyInsets(homeView!!)
    }
    private fun openSignIn() { signInHost.open() }
    private fun openHowItWorks() = infoScreens.openHowItWorks()
    private fun openAbout() = infoScreens.openAbout()
    private fun registerBack() {
        if (backCallback != null) return
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback {
                when {
                    infoScreens.isInfoShown() -> infoScreens.closeInfo()
                    training.isShown() -> training.back()
                    historyShown -> closeHistory()
                    settingsShown -> closeSettings()
                }
            }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback,
            )
        }
    }
    private fun unregisterBack() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }
    override fun downloading(sentence: String) {
        downloadSentence = sentence
        downloadControlOf(firstRunShown, firstRunView, settingsView)?.downloadProgress(0, 0)
    }

    override fun done() {
        downloadSentence = null
        downloadControlOf(firstRunShown, firstRunView, settingsView)?.downloadStopped()
    }
    override fun failed(sentence: String) {
        downloadSentence = sentence
        downloadControlOf(firstRunShown, firstRunView, settingsView)?.downloadStopped()
    }
    override fun looking() { downloadSentence = null; downloadControlOf(firstRunShown, firstRunView, settingsView)?.downloadProgress(0, 0) }
    override fun progress(sentence: String, doneMb: Int, totalMb: Int) {
        downloadSentence = sentence
        val control = downloadControlOf(firstRunShown, firstRunView, settingsView)
        if (sentence == ModelSentences.CHECKING) {
            control?.downloadChecking()
        } else {
            control?.downloadProgress(doneMb, totalMb)
        }
    }
    private companion object {
        const val ICON_LAUNCH_DONE_KEY: String = "icon-launch-done"
    }
}
