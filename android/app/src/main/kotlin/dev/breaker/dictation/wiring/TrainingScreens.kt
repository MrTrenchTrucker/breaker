package dev.breaker.dictation.wiring

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.audio.MicCapture
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.host.windowHeightAfterBarsDp
import dev.breaker.dictation.overlay.ControlMark
import dev.breaker.dictation.ui.HomeControl
import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.createTrainingView
import dev.breaker.shared.tokens.ThemeMode

/**
 * The speech training screens, shown in place of the settings column. Everything is built on first use, so a back
 * press that finds the screens closed builds nothing. The view draws the pages; [TrainingFlow] holds the state.
 *
 * Recording runs on the take worker of the app; server calls run on the speech model's worker, which a model download
 * or delete also uses, so a slow upload never holds a take. The screens register [TrainingClearHook] when the flow is built, so the clear of the training data
 * ends a running take first.
 */
internal class TrainingScreens(
    private val activity: Activity,
    private val app: BreakerApp,
    private val onReturn: () -> View,
) {
    private var shown: Boolean = false

    /** Whether the flow has been built. The pause and resume calls build nothing. */
    private var flowBuilt: Boolean = false

    /** The one main-looper post of the screens: the take level feed and the training flow both queue on it. */
    private val posts = MainLooperPost()

    private val mic: HomeScreenMic by lazy {
        HomeScreenMic(
            context = activity,
            theme = ThemeMode.LIGHT,
            label = TrainingControl.MIC_LABEL,
            cancelLabel = HomeControl.CANCEL,
            sendLabel = TrainingControl.MIC_STOP_LABEL,
            onTap = { flow.micTap() },
            onBegin = {},
            onCancel = { flow.micCancel() },
            onSend = { flow.micStop() },
        )
    }

    /** The level feed of the training take: the training mic gets a level only while a training take records. */
    private val levels: HomeLevelFeed by lazy {
        HomeLevelFeed(
            onLevel = { level -> mic.setLevel(level) },
            main = posts,
            isRecording = { flow.isRecording() },
        )
    }

    private val doneMark: ControlMark by lazy { ControlMark.create(activity, ThemeMode.LIGHT) }

    private val control: TrainingControl by lazy { view as TrainingControl }

    private val view: View by lazy {
        createTrainingView(
            context = activity,
            settings = app.settingsStore,
            micView = mic.view,
            doneMark = doneMark.asView(),
            usableHeightDp = windowHeightAfterBarsDp(activity),
            onShownMode = { mode ->
                mic.setTheme(mode)
                doneMark.setTheme(mode)
            },
        )
    }

    private val flow: TrainingFlow by lazy {
        val io = app.tileHost.modelWorker
        val install: UserModelInstall = userModelInstallFor(app.tileHost.takeWorker, app.phraseHandler, app.filesDir) {
            app.tileHost.micBusy.micBusy()
        }
        val handoff = TakeEndHandoff()
        val wiring: TrainingWiring = trainingWiring(
            filesDir = app.filesDir,
            serverUrl = { app.compositionRoot.serverUrl() },
            addressedSession = { app.compositionRoot.addressedSession() },
            accountId = { accountIdOf(app.compositionRoot.previousIdentity()) },
            capture = LevelTap(
                MicCapture(app.compositionRoot.micSource, onTakeEnded = { failure -> handoff.deliver(failure) }),
                levels,
            ),
            phrase = app.phraseHandler,
            io = io,
            install = install,
            takeEnds = handoff,
        )
        TrainingFlow(
            wiring = wiring,
            control = control,
            mic = mic,
            main = posts,
            delayed = posts,
            work = app.tileHost.takeWorker,
            io = io,
            plainHttp = { isPlainHttpAddress(app.compositionRoot.serverUrl()) },
            installModel = { model, done -> install.install(model, done) },
            usingTrained = { userKeywordStore(app.filesDir).installedDigest() != null },
        ).also { created ->
            control.bind { action -> created.onAction(action) }
            TrainingClearHook.set { wiring.forgetSession(); created.takeEndedByClear() }
            flowBuilt = true
        }
    }

    init {
        trainingLifecycleHooks(
            owner = activity,
            register = { hooks -> activity.application.registerActivityLifecycleCallbacks(hooks) },
            unregister = { hooks -> activity.application.unregisterActivityLifecycleCallbacks(hooks) },
            paused = { paused() },
            resumed = { resumed() },
        )
    }

    /** Shows the training pages in place of the settings column. */
    fun open() {
        shown = true
        flow.open()
        activity.setContentView(view)
        applyInsets(view)
    }

    /** Whether the training pages are the content now. */
    fun isShown(): Boolean = shown

    /** The screens pause: a queued training job check is taken back. Builds nothing when the flow is not built. */
    fun paused() { if (flowBuilt) flow.paused() }

    /** The screens resume: a waiting training job is asked once. Builds nothing when the flow is not built. */
    fun resumed() { if (flowBuilt) flow.resumed() }

    /** Back: the training page returns to the recording page; the recording page closes the screens. */
    fun back() {
        if (flow.back()) return
        shown = false
        flow.closed()
        val settings: View = onReturn()
        activity.setContentView(settings)
        applyInsets(settings)
    }
}

/**
 * Hooks the owning activity's pause, resume and destroy to the training screens. Each callback is compared with the
 * owner by identity, so other activities are ignored. Destroy pauses the screens and removes the hooks.
 */
internal fun trainingLifecycleHooks(
    owner: Any,
    register: (Application.ActivityLifecycleCallbacks) -> Unit,
    unregister: (Application.ActivityLifecycleCallbacks) -> Unit,
    paused: () -> Unit,
    resumed: () -> Unit,
) {
    val hooks: Application.ActivityLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = routeToOwner(owner, activity, resumed)
        override fun onActivityPaused(activity: Activity) = routeToOwner(owner, activity, paused)
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (activity !== owner) return
            paused()
            unregister(this)
        }
    }
    register(hooks)
}

/** Runs [action] only when [activity] is [owner], compared by identity. */
internal fun routeToOwner(owner: Any, activity: Any, action: () -> Unit) {
    if (activity === owner) action()
}

/**
 * The Settings training row for the app: locked without a signed-in account or a stored server address, trained
 * when the user's own keyword model is installed, and standard otherwise.
 */
internal fun trainingRowFor(app: BreakerApp): Int = when {
    app.compositionRoot.addressedSession() == null || app.compositionRoot.serverUrl().isBlank() -> TrainingControl.ROW_LOCKED
    userKeywordStore(app.filesDir).installedDigest() != null -> TrainingControl.ROW_TRAINED
    else -> TrainingControl.ROW_STANDARD
}
