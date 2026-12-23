package dev.breaker.dictation.wiring

import android.content.pm.PackageInfo
import android.content.res.AssetManager
import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.host.MainLooperPost
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.updater.InstallResult
import dev.breaker.dictation.updater.Updater
import dev.breaker.dictation.service.UpdaterNotifications
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The app's one updater: built once from the app's values and started once per process.
 *
 * The updater takes the server address, the admin session, the installed version from the package
 * manager, the key list from the app's assets, and the platform installer and timer. The check blocks,
 * so [start] runs it on its own background thread and never on the main thread. The key list is the
 * asset named update_keys.txt, written only when a key file is named; a missing or unreadable asset gives
 * an empty key list, and an empty key list refuses every update.
 *
 * This object names Android types, so its behaviour is covered by source pins in the app's source-scan tests,
 * and the device checks are listed with the record.
 */
object AppUpdater {
    private const val KEY_ASSET: String = "update_keys.txt"
    private const val UPDATE_START_THREAD: String = "update-start"
    private val starting: AtomicBoolean = AtomicBoolean(false)
    private val lock: Any = Any()
    private var built: Updater? = null
    private var held: UpdateHooks? = null

    /** The answer of the last install request, or null when no install was answered yet. */
    @Volatile
    var lastInstallResult: InstallResult? = null

    /** The app-wide mark of a running install call; every About screen reaches it through [installAnswers]. */
    private val installRunning: InstallRunningMark = InstallRunningMark()

    /** The one holder that carries an install answer to the About screen, handed over on the main thread. */
    internal val installAnswers: InstallAnswerRelay = InstallAnswerRelay(MainLooperPost(), installRunning)

    /** The app's updater, built on first use and kept for the life of the process. */
    fun updater(app: BreakerApp): Updater =
        synchronized(lock) {
            built ?: build(app).also { built = it }
        }

    /**
     * Reads the kept offer, so an installed update takes its notice down, then runs the updater's start and the
     * on-open check. Once per process, off the main thread.
     */
    fun start(app: BreakerApp) {
        if (!starting.compareAndSet(false, true)) return
        Thread(Runnable { runStart(app) }, UPDATE_START_THREAD).start()
    }

    private fun runStart(app: BreakerApp) {
        try {
            val appUpdater: Updater = updater(app)
            appUpdater.heldOffer()
            appUpdater.start()
            onOpenCheck(appUpdater, hooks(app).isAdmin, hooks(app).onUpdateAvailable)
        } catch (e: Exception) {
            // best effort: the next app start tries again
        }
    }

    /** The admin answer and the update notice, made once and given to the build and to the on-open check. */
    private fun hooks(app: BreakerApp): UpdateHooks =
        synchronized(lock) {
            held ?: UpdateHooks(
                isAdmin = { appIsAdmin(app.compositionRoot.addressedSession) },
                onUpdateAvailable = { release -> UpdaterNotifications(app).post(release) },
            ).also { held = it }
        }

    private fun build(app: BreakerApp): Updater =
        buildAppUpdater(
            transport = JdkHttpTransport(app.compositionRoot.serverUrl),
            serverUrl = app.compositionRoot.serverUrl,
            apkFolder = { File(app.cacheDir, "updates").also { it.mkdirs() } },
            pinnedKeys = UpdateKeyList.parse(keyListText(app)),
            isAdmin = hooks(app).isAdmin,
            installedVersionCode = { installedInfo(app).longVersionCode },
            installedVersionName = { installedInfo(app).versionName ?: "" },
            installer = AndroidApkInstaller(app, onSessionFinished = { code -> installAnswers.reportFinished(code) }),
            times = UpdateTimesStore(File(app.filesDir, "updater")),
            nowMs = System::currentTimeMillis,
            scheduler = HandlerTimerScheduler(),
            onInstallResult = { result ->
                lastInstallResult = result
                installAnswers.report(result)
            },
            onUpdateAvailable = hooks(app).onUpdateAvailable,
            apkVersionCode = AndroidApkVersionCodeReader(app),
            heldOffers = HeldOfferFile(File(app.filesDir, "updater")),
            onOfferDropped = { UpdaterNotifications(app).cancel() },
        )

    private fun installedInfo(app: BreakerApp): PackageInfo {
        val info: PackageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        return info
    }

    /**
     * The installed build's name and long code, read from the same package info the updater reads.
     * Null when the package cannot be read or the build has no name, so the About screen shows no version line.
     */
    internal fun installedBuild(app: BreakerApp): InstalledBuild? =
        try {
            val info: PackageInfo = installedInfo(app)
            info.versionName?.let { InstalledBuild(it, info.longVersionCode) }
        } catch (e: Exception) {
            null
        }

    private fun keyListText(app: BreakerApp): String =
        try {
            val assets: AssetManager = app.assets
            assets.open(KEY_ASSET).use { stream -> String(stream.readBytes(), Charsets.UTF_8) }
        } catch (e: Exception) {
            ""
        }
}

/** The installed build as the About screen shows it: its version name and its long version code. */
internal data class InstalledBuild(val name: String, val code: Long)
