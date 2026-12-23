package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.core.port.UpdateChecker
import java.io.File

/** The file name the APK is downloaded to, inside the folder the app gives. */
private const val APK_FILE_NAME = "update.apk"

/**
 * What the app holds of the updater: the checker it calls, the one immediate check the app wiring
 * calls, the start and the stop of the daily timer, and the kept offer.
 *
 * [heldOffer] answers the release of the last offer while it is newer than the installed build and its
 * address is the configured server's, after a restart too, and null otherwise. It reads the app's store, so
 * the caller runs it off the main thread. It never throws.
 */
public class Updater(
    val checker: UpdateChecker,
    val immediate: ImmediateUpdateCheck,
    val start: () -> Unit,
    val stop: () -> Unit,
    val heldOffer: () -> ReleaseInfo? = { null },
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
 * [checkNowThrottled] is the on-open variant: at most once per ten minutes. It keeps its own
 * last-attempt time for the window and also reads the shared last-check time, so a daily check
 * inside the window throttles it too. Within the window it runs nothing and answers null. Otherwise
 * it records the time of the call in its own slot first, then answers [checkNow]. The shared
 * last-check time is written only when that answer is [UpdateCheckResult.UpToDate] or
 * [UpdateCheckResult.Available], as the daily check writes it. A clock or a store that throws
 * answers [UpdateCheckResult.Failed].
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

    /** The time of the last on-open attempt: the throttle's own record, apart from the shared last-check time. */
    @Volatile
    internal var lastOpenAttemptMs: Long? = null

    /** Runs the immediate check and answers it. Never null, never throws, no gate of any kind. */
    public fun checkNow(): UpdateCheckResult =
        try {
            runCheck()
        } catch (_: Exception) {
            UpdateCheckResult.Failed(CheckReasons.UNFINISHED)
        }

    /**
     * Runs the immediate check when neither the shared last-check time nor the on-open slot sits inside
     * the ten-minute window, and answers null when one does. When it runs, the call time goes into the
     * on-open slot first; the shared time is written after an up-to-date or available answer.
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
        if (isThrottled(last, current) || isThrottled(lastOpenAttemptMs, current)) return null
        lastOpenAttemptMs = current
        val result = checkNow()
        if (result is UpdateCheckResult.UpToDate || result is UpdateCheckResult.Available) {
            try {
                times.recordCheckAtMs(current)
            } catch (_: Exception) {
                // best effort: a store that refuses the record does not change the answer
            }
        }
        return result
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
    val apkDownload = ApkDownload(config.transport, config.serverUrl) {
        File(config.apkFolder(), APK_FILE_NAME)
    }
    val offers = OfferedVersionCodes()
    val keeper = OfferKeeper(
        offers,
        config.heldOffers,
        config.installedVersionCode,
        apkDownload::isOwnAddress,
        config.onOfferDropped,
    )
    val check = UpdateCheck(
        fetch,
        config.installedVersionCode,
        config.installedVersionName,
        onOffer = keeper::offered,
        onNoOffer = keeper::withdrawn,
    )
    val scheduled = ScheduledUpdateCheck(
        runCheck = check::check,
        lastCheckAtMs = config.times::lastCheckAtMs,
        recordCheckAtMs = config.times::recordCheckAtMs,
        nowMs = config.nowMs,
        onUpdateAvailable = config.onUpdateAvailable,
    )
    val signatureCheck = SignatureCheck(config.pinnedKeys)
    val verification = UpdateVerification(
        download = apkDownload::download,
        checkSignature = signatureCheck::verify,
    )
    val codeCheck = ApkVersionCodeCheck(
        offeredCode = offers::codeFor,
        readOwnCode = { apk -> config.apkVersionCode.read(apk) },
    )
    val installer = UpdateInstaller(config.installer, config.times::recordUpdateAtMs, config.nowMs)
    val impl = UpdateCheckerImpl(
        runScheduled = { force -> scheduled.check(force) },
        isAdmin = config.isAdmin,
        verifyRelease = { release ->
            val verified = verification.verify(release.version, release.apkUrl, release.sha256, release.signature)
            when (verified) {
                is UpdateVerificationResult.Ready ->
                    codeCheck.check(verified, release.version, release.apkUrl, release.sha256)
                is UpdateVerificationResult.Refused -> verified
            }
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
        heldOffer = keeper::held,
    )
}
