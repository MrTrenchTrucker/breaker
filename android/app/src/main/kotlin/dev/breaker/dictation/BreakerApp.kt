package dev.breaker.dictation

import android.util.Log
import dev.breaker.dictation.audio.MicSource
import kotlinx.coroutines.launch
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.core.port.TextCommitter
import dev.breaker.dictation.history.SqliteHistoryStore
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.host.ProbeStatusRefresh
import dev.breaker.dictation.host.RefusalHold
import dev.breaker.dictation.host.SerialBackground
import dev.breaker.dictation.host.ServiceRefusalNotice
import dev.breaker.dictation.host.TileHost
import dev.breaker.dictation.host.syncScheduler
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.service.AndroidMicPermission
import dev.breaker.dictation.service.AndroidServiceLauncher
import dev.breaker.dictation.service.DictationNotification
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.sync.PullTransport
import dev.breaker.dictation.sync.QueuedSyncService
import dev.breaker.dictation.sync.SyncUploader
import dev.breaker.dictation.wiring.olderRowsTransport
import dev.breaker.dictation.wiring.ArmedSwitch
import dev.breaker.dictation.wiring.Background
import dev.breaker.dictation.wiring.ClearMarkers
import dev.breaker.dictation.wiring.FileOffStore
import dev.breaker.dictation.wiring.PhraseSendHandler
import dev.breaker.dictation.wiring.ServicePhoneQueue
import dev.breaker.dictation.wiring.SessionSync
import dev.breaker.dictation.wiring.SyncWorker
import dev.breaker.dictation.wiring.buildSyncWorker
import dev.breaker.dictation.wiring.SyncingHistoryStore
import dev.breaker.dictation.wiring.attach
import dev.breaker.dictation.wiring.runSaveBackfill
import dev.breaker.dictation.wiring.backfillAllUserTombstonesChecked
import dev.breaker.dictation.wiring.boundedPush
import dev.breaker.dictation.wiring.clearTrainingData
import dev.breaker.dictation.wiring.removeInstalledModel
import dev.breaker.dictation.wiring.signOutClear
import dev.breaker.dictation.wiring.finishStartUpClears
import dev.breaker.dictation.wiring.localAccountChangeGuard
import dev.breaker.dictation.wiring.appMicSource
import dev.breaker.dictation.wiring.appTextCommitter
import dev.breaker.dictation.wiring.pullTransport
import dev.breaker.dictation.wiring.sealedSync
import dev.breaker.dictation.wiring.convertWaitingCopies
import dev.breaker.dictation.wiring.syncAllowed
import java.io.File

/**
 * The application entry; the only place the concrete modules are built for the
 * running app.
 *
 * It owns a single [dev.breaker.dictation.BreakerCompositionRoot], constructed
 * lazily from the app's files directory, the microphone service controller and
 * a supplier of the concrete history store, so wiring happens once and the
 * database is opened only when the history is first used. The history store is
 * built here because [SqliteHistoryStore.create] needs an Android context; the
 * composition root itself stays plain JVM and receives the store typed as the
 * core [HistoryStore] port. The app also owns the one start-up purge: it is
 * scheduled on an app-lifetime coroutine scope off the main thread, and a
 * failure is logged, not thrown, so a damaged database can never take the
 * app down with it.
 *
 * It also keeps the user's switch and the floating tile in step with the microphone service: the
 * [armedSwitch] remembers a switch-off the user chose, and the [tileHost] shows the tile while the
 * service is on and hides it when the service goes off. Both are told by the one state observer set in
 * [onCreate].
 */
class BreakerApp : android.app.Application() {
    private val purgeScope = createPurgeScope()

    /** Whether the phone sets its clock automatically; the purge guard reads it to trust or suspect `now`. */
    private val automaticTimeOn: AutomaticTimeOn by lazy {
        AndroidAutomaticTimeOn(applicationContext.contentResolver)
    }

    /** The two instants the purge guard keeps: when the last purge ran and when a deferral began. */
    private val purgeBookkeeping: PurgeBookkeepingStore by lazy {
        PurgeBookkeepingStore(File(filesDir, PurgeBookkeepingStore.FILE_NAME))
    }

    private val history: SqliteHistoryStore by lazy {
        SqliteHistoryStore.create(applicationContext, SystemClockAdapter)
    }

    /** The sync queue, built once per process; every finished take is queued through the decorator. */
    private val syncService: QueuedSyncService by lazy {
        QueuedSyncService.create(
            applicationContext,
            uploader = syncUploader,
            probe = compositionRoot.probe,
            pullTransport = pullTransportForSync,
            pullSink = if (syncOn) sessionSync.syncRun.guardSink(history) else null,
            runScope = sessionSync.syncRun,
            recordKeys = sealedSync.keys, pendingTransport = sealedSync.pending?.let(sessionSync.syncRun::guardPending),
        )
    }

    private val sealedSync by lazy { compositionRoot.sealedSync(syncOn, sessionSync.onRefused, sessionSync.syncRun::session) } // sealed pushes; null parts unless sync is on
    /** The app's uploader: the real transport over the effective address, the session of the run for each call. */
    private val syncUploader: SyncUploader by lazy { sessionSync.uploader(JdkHttpTransport(compositionRoot.serverUrl)) }

    /** The pull transport: the same pieces the uploader uses, wired only when sync is on. */
    private val pullTransportForSync: PullTransport? by lazy { if (syncOn) sessionSync.syncRun.guardPull(pullTransport(compositionRoot.serverUrl, sessionSync.syncRun::session, onRefused = sessionSync.onRefused)) else null }

    /** One serial background thread for sync drains; the scheduler arms the delayed re-runs on it. */
    private val syncBackground: Background = SerialBackground("breaker-sync")

    /** The parts between the sync queue, the session and Home; see SessionSync. */
    internal val sessionSync: SessionSync by lazy { SessionSync(compositionRoot, filesDir, clearMarkers, ServicePhoneQueue { syncService }, syncOn, dev.breaker.dictation.host.MainLooperPost()) }

    /** The worker: drains the queue after every save, at app start and on its backoff timer. */
    internal val syncWorker: SyncWorker by lazy {
        // D6: while a sign-in clear is in flight the gate reads null, so no pull or push runs over
        // the half-cleared state; commit/abandon clears the marker and the session reads again.
        buildSyncWorker(syncService, syncBackground, syncScheduler(syncBackground), clearMarkers.sessionGate { compositionRoot.addressedSession()?.session },
            pendingCount = { syncService.pendingCount() }, attention = sessionSync.attention, redrawHome = sessionSync::redrawHome)
    }

    /** One decision, read once: is sync allowed in this build. True in every build since the release gate passed. */
    private val syncOn: Boolean by lazy { syncAllowed(applicationInfo.flags) }

    /** Older rows (Load more): null unless sync is on; built through OlderRowsWiring.kt. */
    val olderHistory by lazy { olderRowsTransport(syncOn, compositionRoot.serverUrl, compositionRoot.addressedSession, syncService, onRefused = sessionSync.onRefused, worker = syncWorker, recordKeys = sealedSync.keys) }

    /** The store every save caller reaches: the real store wrapped by the sync decorator. */
    private val decoratedHistoryStore: SyncingHistoryStore by lazy {
        SyncingHistoryStore(inner = history, syncService = syncService, worker = syncWorker).attach(syncService, syncOn)
    }

    /** The app's history: the decorated store with sync on, the plain store with sync off. */
    val historyStore: HistoryStore get() = if (syncOn) decoratedHistoryStore else history

    /** Clear the sync queue, the history tombstones and the installed user model together: one call site, used by sign-out. */
    internal fun clearQueueAndTombstones() {
        signOutClear(clearMarkers, { sessionSync.signOutStep.clearWhenUnowned() }, { history.clearAllTombstones() }, { syncService.clearPullCursor() }, { removeInstalledModel(filesDir) })
    }

    /** The sign-out and sign-in clear markers, one plain file each; see ClearMarkers. */
    private val clearMarkers: ClearMarkers by lazy { ClearMarkers(filesDir) }

    /** The one account-change guard: the markers, the sync clears and the history clears over the app's files. */
    private val accountChangeGuard: dev.breaker.dictation.auth.client.AccountChangeGuard by lazy {
        localAccountChangeGuard(filesDir, clearMarkers, { syncService.clearAll() }, { syncService.clearPullCursor() }, { history.clearAll() }, { history.clearAllTombstones() }, onSignIn = { compositionRoot.dictation.runner.kept?.signInAt(compositionRoot.serverUrl()) }, clearKept = { compositionRoot.dictation.runner.accountChanged() }, clearTraining = { clearTrainingData(filesDir) })
    }

    /** Best-effort push of pending deletes before sign-out, bounded to 5 s. pushPending runs on its
     * own worker thread with Future.get(5, SECONDS); on timeout it is abandoned and sign-out moves
     * on, so a hanging push never blocks sign-out. Swallows every outcome so a timeout, a failure
     * or an exception never blocks or fails sign-out. */
    internal fun signOutPush() {
        boundedPush({ syncService.pushPending() }, 5_000)
    }

    /**
     * Switches the microphone service on and off. Built on first use, after the
     * application context exists.
     */
    val dictationServiceController: DictationServiceController by lazy {
        DictationServiceController(
            AndroidMicPermission(applicationContext),
            AndroidServiceLauncher(applicationContext),
        )
    }
    /** The dictated-text committer, built once from the application context. */
    val textCommitter: TextCommitter by lazy { appTextCommitter(applicationContext) }

    /** The microphone the capture reads, built once from the application context. */
    val realMicSource: MicSource by lazy {
        val audioManager = applicationContext.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        appMicSource(audioManager)
    }

    val compositionRoot: dev.breaker.dictation.BreakerCompositionRoot by lazy {
        BreakerCompositionRoot(
            filesDir = filesDir,
            history = { historyStore },
            serviceController = dictationServiceController,
            committer = textCommitter,
            micSource = realMicSource,
            background = OneShotBackground(),
        ).also { it.accountChangeGuard = { accountChangeGuard } }.also { it.rekey.newPass = { dev.breaker.dictation.wiring.resealPass(it) { id -> syncService.isQueued(id) } } }.also { it.rekey.waiting = { it.convertWaitingCopies(syncService) } }.also { it.handoffMain = dev.breaker.dictation.host.MainLooperPost() }
    }

    /** One status refresh per Settings open: coalesced, bounded, drawn once on the main thread. */
    internal val probeStatusRefresh: ProbeStatusRefresh by lazy {
        ProbeStatusRefresh(refreshProbe = { compositionRoot.probe.measureEntries() })
    }

    /** The on and off switch over the service; a switch-off is kept in a small file of the app. */
    internal val armedSwitch: ArmedSwitch by lazy {
        ArmedSwitch(dictationServiceController, FileOffStore(File(filesDir, "dictation-off")))
    }

    /** The spoken-send handler of the tile host, given to the Home take. */
    internal val phraseHandler: PhraseSendHandler get() = tileHost.phrase

    /** The floating tile and the speech model download, built on first use. */
    internal val tileHost: TileHost by lazy {
        TileHost(applicationContext, compositionRoot, armedSwitch::isOn)
    }

    /** The refusal a refused foreground leaves for the launcher activity to show on its next resume. */
    internal val refusalHold: RefusalHold = RefusalHold()

    /** What a refused foreground leaves: the held sentence, and a notice when the user permits notifications. */
    internal val serviceRefusal: ServiceRefusalNotice by lazy {
        ServiceRefusalNotice(
            hold = { sentence -> refusalHold.set(sentence) },
            notificationPermitted = { DictationNotification.notificationsPermitted(this) },
            postNotice = { sentence -> DictationNotification.postRefusal(this, sentence) },
        )
    }

    /** The app's settings, proxied through the lazily-built composition root. */
    val settingsStore: SettingsStore get() = compositionRoot.settingsStore
    override fun attachBaseContext(base: android.content.Context) { super.attachBaseContext(base); CrashReporter.install(this) }

    override fun onCreate() {
        super.onCreate()
        scheduleAppStartPurge(
            purgeScope,
            purge = {
                // Crash-safe clears: if a previous sign-out or sign-in died mid-clear, finish it
                // (queue, cursor, rows, tombstones, owner) and remove its marker, then skip the
                // backfill this start so no delete is re-queued over a tombstone being cleared.
                val clearFinished = finishStartUpClears(
                    markers = clearMarkers,
                    filesDir = filesDir,
                    previousIdentity = compositionRoot.previousIdentity,
                    clearQueue = { syncService.clearAll() },
                    clearCursor = { syncService.clearPullCursor() },
                    clearRows = { history.clearAll() },
                    clearTombstones = { history.clearAllTombstones() },
                    clearTraining = { clearTrainingData(filesDir) },
                    clearInstalledModel = { removeInstalledModel(filesDir) },
                    endSession = { sessionSync.endOnThisPhone() },
                    endSessionWithoutKeys = { sessionSync.endWithoutKeys() },
                )
                // Start-up purge + backfill, in one port-taking function: the guard decides the purge,
                // and the backfill runs only when sync is on and no clear just finished. The logic
                // lives in runStartUpAfterClear so a test can drive it; a source pin holds this call.
                runStartUpAfterClear(
                    clearFinished = clearFinished,
                    syncOn = syncOn,
                    now = SystemClockAdapter.nowEpochMillis(),
                    autoTimeOn = automaticTimeOn.isOn(),
                    purgeStore = purgeBookkeeping,
                    purge = { history.purgeExpired() },
                    backfill = { outcome ->
                        purgeScope.launch {
                            try {
                                // The walk and the tombstone sweep run in this one coroutine, the sweep only
                                // after a complete walk and under the row purge's clock guard.
                                backfillThenSweep(
                                    outcome = outcome,
                                    walk = {
                                        backfillAllUserTombstonesChecked(
                                            pendingIds = { limit -> history.pendingTombstoneIds(limit) },
                                            pendingIdsAfter = { lastId, limit -> history.pendingTombstoneIdsAfter(lastId, limit) },
                                            isDeleteQueued = { syncService.isDeleteQueued(it) },
                                            enqueueDelete = { syncService.enqueueDelete(it) },
                                        )
                                    },
                                    sweep = { history.sweepExpiredTombstones() },
                                )
                                runSaveBackfill(syncOn, syncService, history) { e -> Log.w("BreakerApp", "start-up re-queued or could not re-queue a saved take", e) }
                            } catch (e: Exception) {
                                // Swallowed: retried on the next start.
                            }
                        }
                    },
                )
            },
            onFailure = { e -> Log.w("BreakerApp", "start-up purge failed", e) },
        ); dev.breaker.dictation.wiring.startWakeGuard(this, SystemClockAdapter::nowEpochMillis)
        // Before anything asks for the server address: a new phone takes the one its own server put into this app.
        dev.breaker.dictation.wiring.seedServerAddressAtStart(assets::open, settingsStore, filesDir)
        dictationServiceController.setStateObserver { armed, reason ->
            armedSwitch.onStateChanged(armed, reason)
            tileHost.onArmedChanged(armed)
        }
        if (syncOn) sessionSync.sendAfterSignIn { syncWorker }
        // Start the sync worker at app start: a drain runs after every save, at app start and on the backoff timer.
        if (syncOn) syncWorker.onStart()
        dev.breaker.dictation.wiring.finishRekeyAtStart(clearMarkers, OneShotBackground()) { compositionRoot.rekey.finish() }
        dev.breaker.dictation.wiring.AppUpdater.start(this)
    }

    override fun onTerminate() {
        super.onTerminate()
        // Stop the worker cleanly: no further triggers start a drain and a pending delayed run is cancelled.
        if (syncOn) syncWorker.stop()
    }
}
