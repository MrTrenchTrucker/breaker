package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.updater.ApkInstaller
import dev.breaker.dictation.updater.ApkVersionCodeReader
import dev.breaker.dictation.updater.HeldOfferStore
import dev.breaker.dictation.updater.InMemoryHeldOffers
import dev.breaker.dictation.updater.InstallResult
import dev.breaker.dictation.updater.TimerScheduler
import dev.breaker.dictation.updater.UpdateTimes
import dev.breaker.dictation.updater.Updater
import dev.breaker.dictation.updater.UpdaterConfig
import dev.breaker.dictation.updater.buildUpdater
import java.io.File

/**
 * Builds the updater from the app's values. Every value is passed through by name to the updater's
 * config with no change, so the app decides the values and the updater decides the behaviour.
 *
 * This file names no Android type, so a JVM test can build it with fakes.
 */
internal fun buildAppUpdater(
    transport: HttpTransport,
    serverUrl: () -> String,
    apkFolder: () -> File,
    pinnedKeys: List<ByteArray>,
    isAdmin: () -> Boolean,
    installedVersionCode: () -> Long,
    installedVersionName: () -> String,
    installer: ApkInstaller,
    times: UpdateTimes,
    nowMs: () -> Long,
    scheduler: TimerScheduler,
    onInstallResult: (InstallResult) -> Unit,
    onUpdateAvailable: (ReleaseInfo) -> Unit,
    apkVersionCode: ApkVersionCodeReader = ApkVersionCodeReader { null },
    heldOffers: HeldOfferStore = InMemoryHeldOffers(),
    onOfferDropped: () -> Unit = { },
): Updater =
    buildUpdater(
        UpdaterConfig(
            transport = transport,
            serverUrl = serverUrl,
            apkFolder = apkFolder,
            pinnedKeys = pinnedKeys,
            isAdmin = isAdmin,
            installedVersionCode = installedVersionCode,
            installedVersionName = installedVersionName,
            installer = installer,
            times = times,
            nowMs = nowMs,
            scheduler = scheduler,
            onInstallResult = onInstallResult,
            onUpdateAvailable = onUpdateAvailable,
            apkVersionCode = apkVersionCode,
            heldOffers = heldOffers,
            onOfferDropped = onOfferDropped,
        ),
    )

/**
 * True only when [session] gives a session and that session belongs to an admin. A missing session is
 * not an admin, and an exception from [session] counts as not an admin.
 */
internal fun appIsAdmin(session: () -> AddressedSession?): Boolean =
    try {
        val addressed: AddressedSession? = session()
        addressed != null && addressed.session.isAdmin
    } catch (e: Exception) {
        false
    }

/** The app's admin answer and update notice, held together so the daily check and the on-open check share them. */
internal class UpdateHooks(
    val isAdmin: () -> Boolean,
    val onUpdateAvailable: (ReleaseInfo) -> Unit,
)

/**
 * The on-open check, run after the updater start on each app start. It is for an admin: for anyone else
 * it answers null, sends nothing and records no time, and the daily rule of the start covers them. For an
 * admin it runs the throttled immediate check, and an available answer goes to [onUpdateAvailable], the
 * callback the daily check uses. Inside the updater's on-open window it answers null and tells nobody, so
 * a start whose daily check has recorded its time adds nothing. An exception from the callback reaches the
 * caller.
 */
internal fun onOpenCheck(
    updater: Updater,
    isAdmin: () -> Boolean,
    onUpdateAvailable: (ReleaseInfo) -> Unit,
): UpdateCheckResult? {
    if (!isAdmin()) return null
    val result: UpdateCheckResult? = updater.immediate.checkNowThrottled()
    if (result is UpdateCheckResult.Available) onUpdateAvailable(result.release)
    return result
}
