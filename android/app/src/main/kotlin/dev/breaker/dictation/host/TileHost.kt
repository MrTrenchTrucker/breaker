package dev.breaker.dictation.host

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.SettingsLauncherActivity
import dev.breaker.dictation.audio.MicReleaseWatcher
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.service.ModelNotifications
import dev.breaker.dictation.service.DictationNotification
import dev.breaker.dictation.service.NotificationRoute
import dev.breaker.dictation.wiring.CompositeLevelSink
import dev.breaker.dictation.wiring.DisplayWatch
import dev.breaker.dictation.wiring.ForwardingDownloadNotice
import dev.breaker.dictation.wiring.KeyboardTileWiring
import dev.breaker.dictation.wiring.LevelFeed
import dev.breaker.dictation.wiring.LevelSink
import dev.breaker.dictation.wiring.MicBusyPort
import dev.breaker.dictation.wiring.MicBusyPortForwarder
import dev.breaker.dictation.wiring.ModelDownloadNotice
import dev.breaker.dictation.wiring.ModelDownloader
import dev.breaker.dictation.wiring.NoticeClearingTilePort
import dev.breaker.dictation.wiring.Opener
import dev.breaker.dictation.wiring.OwnedTakePort
import dev.breaker.dictation.wiring.StoreModelReady
import dev.breaker.dictation.wiring.RecordReady
import dev.breaker.dictation.wiring.appMeteredNow
import dev.breaker.dictation.wiring.TakeOwner
import dev.breaker.dictation.wiring.TakeOwnerKind
import dev.breaker.dictation.wiring.TakePortAdapter
import dev.breaker.dictation.wiring.PhraseSendHandler
import dev.breaker.dictation.wiring.TileCoordinator
import dev.breaker.dictation.wiring.keywordPhraseSource
import dev.breaker.dictation.wiring.KeywordAutoDownload
import dev.breaker.dictation.wiring.keywordDownloaderFor
import dev.breaker.dictation.wiring.keywordModelInstalled
import dev.breaker.dictation.wiring.thenOnDone
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.wiring.phraseHandlerFor
import dev.breaker.dictation.wiring.tileSpokenTake
import dev.breaker.dictation.wiring.WakeGestureGate
import dev.breaker.dictation.core.model.WakeGestureMode
import dev.breaker.dictation.wiring.appGesture
import dev.breaker.dictation.wiring.appReleaseWatcher
import dev.breaker.dictation.wiring.appTakenClipboard
import dev.breaker.dictation.wiring.modelInstallPortFor
import dev.breaker.dictation.wiring.DownloadOutcome
import dev.breaker.dictation.wiring.ModelDeletion
import dev.breaker.dictation.wiring.ModelSelectWriter
import dev.breaker.dictation.wiring.StoreModelDelete
import dev.breaker.dictation.wiring.modelSelectWriterFor
import dev.breaker.dictation.commit.KeyboardProbeReadings

/**
 * Where the floating tile and the speech model download are put together for the running app.
 *
 * The tile follows the microphone service: [onArmedChanged] is called from whichever thread changes
 * the service, and the coordinator behind it is reached only through a post to the main looper, where
 * the tile may be touched. The taps of the tile arrive on the main looper and go the same way. The
 * coordinator is built on first use.
 *
 * The download has a thread of its own, so a long download never holds up a dictation, and it uses
 * the same model store the speech engine reads from. [requestDownload] is the one entry point; the
 * settings button calls it and a later first-run step calls the same method.
 *
 * The shake gesture is started when the service goes on and stopped when it goes off,
 * both on the main looper and in the order the changes happened; its trigger reaches the coordinator
 * through the same post as a tap on the tile. A shake only shows the tile.
 * A shake reaches the coordinator only while the Wake Gesture switch is on; the switch is read on every
 * shake (WakeGestureGate), so a toggle works at once in both directions. The sensor still starts whenever
 * the service goes on: while the switch is off it runs and its shakes are ignored, a small battery cost.
 * The display-change listener is started when the service goes on and stopped when it goes off, on the main
 * looper beside the shake gesture, and tells the tile once per real change of the default display.
 * [onLauncherVisible] shows the tile again when the
 * launcher comes to the front while the switch is on, because the permission to draw over other
 * apps may have been given since the tile could not be shown; showing a tile that is shown is safe.
 * The switch is read on the main looper before the coordinator is touched, so a launcher start with
 * the switch off builds nothing.
 *
 * It is also the [Opener] of the tile: a tap on an idle or failed tile opens the launcher, on the
 * model route when no model is installed.
 */
internal class TileHost(
    private val context: Context,
    private val root: BreakerCompositionRoot,
    private val isOn: () -> Boolean,
) : Opener {

    private val main = MainLooperPost()
    private val notifications = ModelNotifications(context)
    private val gesture = appGesture(context)
    private val selectedId: () -> String = { root.settingsStore.load().modelSize }
    private val wakeGate = WakeGestureGate(
        mode = { root.settingsStore.load().wakeGestureMode },
        keyboardUp = { KeyboardProbeReadings.current()?.imeWindow ?: false },
    )

    private val tile: OverlayTilePort = OverlayTilePort(
        context = context,
        settings = root.settingsStore,
        onTap = { toCoordinator { it.onTap() } },
        onBegin = { toCoordinator { it.onBegin() } },
        onCancel = { toCoordinator { it.onCancel() } },
        onSend = { toCoordinator { it.onSend() } },
        onCloseRequested = { toCoordinator { it.onCloseRequested() } },
        onNoticeDismissed = { main.post { noticePort.onNoticeDismissed() } },
    )

    private val noticePort = NoticeClearingTilePort(tile, main, onDismissed = { setNotificationLine(null) })

    private val displayWatch: DisplayWatch = DisplayWatch(DisplayChangeAndroid(context, main)) { tile.onDisplayChanged() }

    /** The one serial worker of the dictation take: the tile coordinator and the Home take both run on it. */
    internal val takeWorker: SerialBackground by lazy { SerialBackground("breaker-dictation") }

    /** Which path holds the running take: a begin that records sets it, and every settle of the take clears it. */
    internal val takeOwner: TakeOwner = TakeOwner()

    /** The one spoken-send handler of the app, made on first use over the take worker; the root's slot is bound to it then. */
    internal val phrase: PhraseSendHandler by lazy { phraseHandlerFor(takeWorker, main, keywordPhraseSource(root.modelStore, context.filesDir)).also { root.phraseSlot.bind(it) } }

    /** The composite level sink: the tile's feed is already there; the Home mic adds its own. */
    private val compositeLevelSink = CompositeLevelSink()

    /** The one microphone release watcher for the app, built on first use from the application context. */
    private val releaseWatcher: MicReleaseWatcher by lazy { appReleaseWatcher(context) }

    /** The record gate of the tile and the Home mic (ADR-054): one instance, read on every tap; it never dials. */
    internal val recordReady: RecordReady = RecordReady(
        StoreModelReady(root.modelStore, selectedId),
        mode = { root.settingsStore.load().mode },
        serverAddressSet = { root.serverUrl().isNotBlank() },
        serverSeenDown = { root.probe.cachedAnswer(root.serverUrl()) == false },
        onRefused = { root.refreshProbeInBackground() },
    )

    private val coordinator: TileCoordinator by lazy {
        val c = TileCoordinator(
            noticePort,
            main,
            takeWorker,
            tileSpokenTake(OwnedTakePort(TakePortAdapter(root.dictation.runner), takeOwner, TakeOwnerKind.TILE), phrase) { toCoordinator { it.onSend() } },
            recordReady,
            notifications,
            this,
            appTakenClipboard(context),
            { text -> setNotificationLine(text) },
            root.historyStore,
            main,
        )
        c.yield.releaseWatch = { releaseWatcher }
        val wiring = KeyboardTileWiring({ ime, focus, timeMs -> c.onKeyboardReading(ime, focus, timeMs) }, main)
        wiring.start()
        c
    }

    /** The Home's mic busy port: reads the shared flag, wires the one listener, forwards the begin answers. */
    internal val micBusy: MicBusyPort by lazy { MicBusyPortForwarder(coordinator.yield) }

    init {
        root.onTakeEnded = { val m = takeOwner.mark(); toCoordinator { takeOwner.settledIf(m); it.onTakeEnded() } }
        root.onMicTaken = { val m = takeOwner.mark(); toCoordinator { takeOwner.settledIf(m); it.onTakeMicTaken() } }
        root.onDeviceFailure = { fallback -> val m = takeOwner.mark(); toCoordinator { takeOwner.settledIf(m); if (!it.onTakeFailed()) fallback() } }
        root.levelSink = compositeLevelSink
        root.noPhoneModelHint = { recordReady.noPhoneModelInAuto() }
        compositeLevelSink.add(LevelFeed(noticePort, main) { root.dictation.runner.sessionState == DictationState.RECORDING })
    }

    /** Adds a level sink for the Home mic to the composite sink. The tile's sink is already there. */
    fun addHomeLevelSink(sink: LevelSink) {
        compositeLevelSink.add(sink)
    }

    /** Removes a Home level sink added with [addHomeLevelSink]. */
    fun removeHomeLevelSink(sink: LevelSink) {
        compositeLevelSink.remove(sink)
    }

    private val forwardingNotice = ForwardingDownloadNotice(notifications)
    /** The one serial background of the speech model: the download and the delete both run on it, in order. */
    private val modelBackground = SerialBackground("breaker-model-download")
    private val downloader = ModelDownloader(
        installer = modelInstallPortFor(root.modelStore),
        selectedId = selectedId,
        background = modelBackground,
        main = main,
        notice = forwardingNotice,
        metered = appMeteredNow(context),
    )
    /** The keyword model's downloader, on the speech model's serial background so the two installs never overlap. */
    private val keywordDownloader = keywordDownloaderFor(root.modelStore, modelBackground, main, appMeteredNow(context))
    /** Downloads the keyword model by itself, never on mobile data: when the service goes on and after a speech model is downloaded. */
    private val keywordAuto = KeywordAutoDownload(
        installed = { keywordModelInstalled(root.modelStore) },
        metered = appMeteredNow(context),
        request = { onFinished -> keywordDownloader.requestDownload(KEYWORD_MODEL_ID, onFinished) },
    )
    private val modelDeletion = ModelDeletion(
        StoreModelDelete(root.modelStore, { root.settingsStore.load().modelSize }, { downloader.downloadingId() }),
        modelBackground,
        main,
    )
    private val deleteSlot = DeleteListenerSlot()
    private val modelSelect: ModelSelectWriter = modelSelectWriterFor(root.settingsStore, root.modelStore)

    /** Sets the notification line to a text of a taken take (or clears it when null). Main thread only. */
    private fun setNotificationLine(text: String?) {
        main.post {
            val manager = context.getSystemService(NotificationManager::class.java)
            try {
                manager.notify(
                    DictationNotification.NOTIFICATION_ID,
                    if (text == null) {
                        DictationNotification.build(context)
                    } else {
                        DictationNotification.withText(context, text)
                    }
                )
            } catch (e: RuntimeException) {
                // The platform refused the notification; there is nothing else to show it with.
            }
        }
    }

    /** Shows the tile when the service goes on and hides it when it goes off. The sensor starts when the
     * service goes on; a shake reaches the coordinator only while the Wake Gesture switch is on. Any thread. */
    fun onArmedChanged(armed: Boolean) {
        main.post { if (armed) gesture.start { if (wakeGate.mayShake()) toCoordinator { it.onShake() } } else gesture.stop() }
        main.post { if (armed) displayWatch.start() else displayWatch.stop() }
        toCoordinator { it.onArmedChanged(armed) }
        main.post { if (armed) keywordAuto.maybeStart() }
    }

    /** Shows the tile again when the switch is on, for a tile that could not be shown before. Any thread. */
    fun onLauncherVisible() {
        main.post { if (isOn()) coordinator.onArmedChanged(true) }
    }

    /** Starts the download of the speech model the settings select. Call it on the main thread. */
    fun requestDownload() {
        downloader.requestDownload(thenOnDone({}) { keywordAuto.maybeStart() })
    }

    /** Starts the download of the model [id], answering [onFinished] when it ends. Call it on the main thread. */
    fun requestDownload(id: String, onFinished: (DownloadOutcome) -> Unit = {}) {
        downloader.requestDownload(id, thenOnDone(onFinished) { keywordAuto.maybeStart() })
    }

    /** The id of the model downloading now, or null when no download runs. */
    fun downloadingModelId(): String? = downloader.downloadingId()

    /**
     * Deletes the model [id] on the speech model's background, unless it is in use or downloading. [onFinished]
     * is answered on the main thread with whether its files were removed.
     */
    fun deleteModel(id: String, onFinished: (Boolean) -> Unit = {}) {
        modelDeletion.request(id) { removed ->
            onFinished(removed)
            deleteSlot.answer(removed)
        }
    }

    /** Sets the listener of model deletes, answered on the main thread after each delete's own answer; null clears it. */
    fun setDeleteListener(listener: ((Boolean) -> Unit)?) {
        deleteSlot.set(listener)
    }

    /** Makes the installed model [id] the model in use, on the main thread, through the settings store; answers whether it was saved. */
    fun useModel(id: String): Boolean = modelSelect.select(id)

    /** Sets the in-app download listener (called by the activity in onResume). */
    fun setDownloadListener(listener: ModelDownloadNotice?) {
        forwardingNotice.setListener(listener)
    }

    override fun openLauncher(route: String?) {
        try {
            val intent = Intent(context, SettingsLauncherActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (route != null) intent.putExtra(NotificationRoute.EXTRA_ROUTE, route)
            context.startActivity(intent)
        } catch (e: RuntimeException) {
            // The platform refused to open the launcher; the tile stays as it is.
        }
    }

    private fun toCoordinator(block: (TileCoordinator) -> Unit) {
        main.post { block(coordinator) }
    }
}

/**
 * The one listener of model deletes. Its owner sets it and clears it; a delete answers whatever is set at the
 * time of the answer, and nothing once it is cleared, so no view or activity is kept after its owner lets go.
 */
internal class DeleteListenerSlot {
    private var listener: ((Boolean) -> Unit)? = null

    /** Replaces the listener; null clears it. */
    fun set(next: ((Boolean) -> Unit)?) {
        listener = next
    }

    /** Answers the listener, when one is set, with whether the model's files were removed. */
    fun answer(removed: Boolean) {
        listener?.invoke(removed)
    }
}
