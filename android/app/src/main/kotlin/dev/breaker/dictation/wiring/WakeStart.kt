package dev.breaker.dictation.wiring

import android.app.ApplicationExitInfo
import android.os.Build
import dev.breaker.dictation.BreakerApp
import dev.breaker.dictation.CrashReporter
import dev.breaker.dictation.ExitRecord
import dev.breaker.dictation.host.MainLooperPost
import java.io.File

/** The platform exit reasons the guard reads. Each equals the platform constant of the same name. */
internal const val EXIT_UNKNOWN: Int = ApplicationExitInfo.REASON_UNKNOWN
internal const val EXIT_EXIT_SELF: Int = ApplicationExitInfo.REASON_EXIT_SELF
internal const val EXIT_SIGNALED: Int = ApplicationExitInfo.REASON_SIGNALED
internal const val EXIT_LOW_MEMORY: Int = ApplicationExitInfo.REASON_LOW_MEMORY
internal const val EXIT_CRASH: Int = ApplicationExitInfo.REASON_CRASH
internal const val EXIT_CRASH_NATIVE: Int = ApplicationExitInfo.REASON_CRASH_NATIVE
internal const val EXIT_PERMISSION_CHANGE: Int = ApplicationExitInfo.REASON_PERMISSION_CHANGE
internal const val EXIT_USER_REQUESTED: Int = ApplicationExitInfo.REASON_USER_REQUESTED
internal const val EXIT_USER_STOPPED: Int = ApplicationExitInfo.REASON_USER_STOPPED
internal const val EXIT_DEPENDENCY_DIED: Int = ApplicationExitInfo.REASON_DEPENDENCY_DIED
internal const val EXIT_FREEZER: Int = ApplicationExitInfo.REASON_FREEZER

/** The exit reasons that count as an early death: a crash, or a system kill by signal. */
internal val COUNTED_EXIT_REASONS: Set<Int> = setOf(EXIT_CRASH_NATIVE, EXIT_CRASH, EXIT_SIGNALED, EXIT_UNKNOWN)

/**
 * Runs the guard for [app] in onCreate, after the start-up purge is scheduled and before the state observer and
 * every other statement that can arm listening: the check first, then the notice held for the launcher, then the
 * launch marker, then the marker is registered for WakeListening. attachBaseContext is not used: the application
 * context is null there. The caller passes the clock. A failure never stops the app from starting.
 */
internal fun startWakeGuard(app: BreakerApp, clock: () -> Long) {
    val guard = WakeGuard(
        dir = app.filesDir,
        clock = clock,
        timer = MainLooperPost(),
        voiceOn = { app.settingsStore.load().wakeListening },
        turnVoiceOff = { app.settingsStore.save(app.settingsStore.load().copy(wakeListening = false)) },
        writeLog = { name, text -> File(app.getExternalFilesDir(null) ?: app.filesDir, name).writeText(text, Charsets.UTF_8) },
        previousExit = { launchedAt -> previousExitFor(Build.VERSION.SDK_INT, { CrashReporter.exitRecords(app) }, launchedAt, clock()) },
    )
    try {
        guard.checkAtStart()
    } catch (e: Exception) {
        // The check stopped early; the app starts, and the markers decide at the next start.
    }
    WakeNotice.restore(app.filesDir, app.refusalHold)
    try {
        guard.markLaunch()
    } catch (e: Exception) {
        // No launch marker: this launch is not counted if it dies early.
    }
    WakeMarkerSlot.current = guard
}

/**
 * The verdict on the previous process. Below API 30 the history is not read, so every early death counts, as before.
 * On API 30 and up a lookup that throws, or a history with no record of the previous launch, counts nothing.
 */
internal fun previousExitFor(sdk: Int, lookup: () -> List<ExitRecord>, launchedAt: Long?, startedAt: Long): PreviousExit {
    if (sdk < Build.VERSION_CODES.R) return PreviousExit.Unsupported
    val records: List<ExitRecord> = try {
        lookup()
    } catch (e: Exception) {
        return PreviousExit.Unrecorded("lookup failed: ${e.javaClass.simpleName}")
    }
    return matchPreviousExit(records, launchedAt, startedAt)
}

/**
 * The record of the previous launch: the newest record that ended after that launch started and no later than [startedAt].
 * The history is newest first. Without a launch time nothing is matched, so no record counts.
 */
internal fun matchPreviousExit(records: List<ExitRecord>, launchedAt: Long?, startedAt: Long): PreviousExit {
    if (launchedAt == null) return PreviousExit.Unrecorded("no launch to match")
    val record = records.firstOrNull { it.timestampMillis >= launchedAt && it.timestampMillis <= startedAt }
        ?: return PreviousExit.Unrecorded("no record of the previous launch")
    return PreviousExit.Recorded(record.reason)
}
