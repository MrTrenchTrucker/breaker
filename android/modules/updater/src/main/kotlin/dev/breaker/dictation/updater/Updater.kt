package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.core.port.UpdateChecker
import java.io.File

/** The file name the APK is downloaded to, inside the folder the app gives. */
private const val APK_FILE_NAME = "update.apk"

/**
 * What the app holds of the updater: the checker it calls, the one immediate check the app wiring
 * calls, and the start and the stop of the daily timer.
 */
public class Updater(
    val checker: UpdateChecker,
    val immediate: ImmediateUpdateCheck,
    val start: () -> Unit,
    val stop: () -> Unit,
)

/**
 * The one non-admin immediate check: the chokepoint a check that always runs goes through, and its
 * throttled on-open variant.
 *
 * [checkNow] always runs the immediate check: there is no due schedule and no force gate, and any
 * person may ask, admin or not. It never returns null and never throws: a check that cannot run
 * answers [UpdateCheckResult.Failed]. It reads and writes no time, so the daily schedule keeps its
 * own record of the last check and a manual check changes no wait.
 *
 * [checkNowThrottled] is the on-open variant: at most once per ten minutes, on the existing time
 * store's last-check slot. Within the window it runs nothing and answers null; once the window has
 * passed it records the time of the call first (best effort, so a check that throws cannot be
 * retried inside the window) and then answers [checkNow]. A clock or a store that throws answers
 * [UpdateCheckResult.Failed]. The record it writes is the daily schedule's record too: the daily
 * check counts an on-open check as the last check.
 */
public class ImmediateUpdateCheck(
    private val runCheck: () -> UpdateCheckResult,
    private val times: UpdateTimes,
    private val nowMs: () -> Long,
) {
    private companion object {
        /** The on-open window: ten minutes in milliseconds. */
        const val THROTTLE_MS: Long = 600_000L
    }

    /** Runs the immediate check and answers it. Never null, never throws, no gate of any kind. */
    public fun checkNow(): UpdateCheckResult =
        try {
            runCheck()
        } catch (_: Exception) {
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED)
        }

    /**
     * Runs the immediate check when the last check on the time store is older than ten minutes, and
     * answers null when it is not. When it runs, the time of the call is recorded first, best effort.
     */
    public fun checkNowThrottled(): UpdateCheckResult? {
        val current = try {
            nowMs()
        } catch (_: Exception) {
            return UpdateCheckResult.Failed(CheckReasons.UNFINISHED)
        }
        val last = try {
            times.lastCheckAtMs()
        } catch (_: Exception) {
            return UpdateCheckResult.Failed(CheckReasons.UNFINISHED)
        }
        if (isThrottled(last, current)) return null
        try {
            times.recordCheckAtMs(current)
        } catch (_: Exception) {
            // best effort: a store that refuses the record does not block the check
        }
        return checkNow()
    }

    /** True when the last check [last] sits inside the ten-minute window before [nowMs]. */
    private fun isThrottled(last: Long?, nowMs: Long): Boolean {
        if (last == null) return false
        val gap = try {
            Math.subtractExact(nowMs, last)
        } catch (_: ArithmeticException) {
            return false // a gap too large for a Long is far more than the window: not throttled
        }
        return gap >= 0L && gap < THROTTLE_MS
    }
}

/**
 * Builds the updater from [config] and wires the steps together. Nothing runs here: no check, no
 * download and no timer start.
 */
public fun buildUpdater(config: UpdaterConfig): Updater {
    val fetch = ManifestFetch(config.transport, config.serverUrl)
    val check = UpdateCheck(fetch, config.installedVersionCode, config.installedVersionName)
    val scheduled = ScheduledUpdateCheck(
        runCheck = check::check,
        lastCheckAtMs = config.times::lastCheckAtMs,
        recordCheckAtMs = config.times::recordCheckAtMs,
        nowMs = config.nowMs,
        onUpdateAvailable = config.onUpdateAvailable,
    )
    val apkDownload = ApkDownload(config.transport, config.serverUrl) {
        File(config.apkFolder(), APK_FILE_NAME)
    }
    val signatureCheck = SignatureCheck(config.pinnedKeys)
    val verification = UpdateVerification(
        download = apkDownload::download,
        checkSignature = signatureCheck::verify,
    )
    val installer = UpdateInstaller(config.installer, config.times::recordUpdateAtMs, config.nowMs)
    val impl = UpdateCheckerImpl(
        runScheduled = { force -> scheduled.check(force) },
        isAdmin = config.isAdmin,
        verifyRelease = { release ->
            verification.verify(release.version, release.apkUrl, release.sha256, release.signature)
        },
        installReady = installer::install,
        onInstallResult = config.onInstallResult,
    )
    val immediate = ImmediateUpdateCheck(
        runCheck = check::check,
        times = config.times,
        nowMs = config.nowMs,
    )
    val timer = UpdateTimer(runCheck = { scheduled.check(false) }, scheduler = config.scheduler)
    return Updater(
        checker = impl,
        immediate = immediate,
        start = timer::start,
        stop = timer::stop,
    )
}
