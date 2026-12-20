package dev.breaker.dictation

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import dev.breaker.dictation.host.OneShotBackground
import dev.breaker.dictation.host.installUncaughtHandler
import dev.breaker.dictation.host.runBoundedOnOwnThread
import java.io.File
import java.time.Instant

/**
 * The Android side of the crash reporter. [install] runs first in the application's attachBaseContext: it
 * installs the uncaught-exception handler, which writes a report and then hands the crash to the handler
 * installed before it, and it starts a background write of the process exit reasons the system kept for the app.
 * Each report goes to the app's external files folder and to the public Downloads folder, so the file can be
 * found and shared without a storage permission. Threads are not named here: the host layer owns them. Every
 * step is wrapped, because a failure to report must never be the reason an app fails to start.
 */
object CrashReporter {

    /** The public folder the reports are written into, through MediaStore. */
    private const val DOWNLOAD_FOLDER = "Download/Breaker"

    /** The file that holds the time of the newest exit record written so far. */
    private const val MARKER_FILE = "crash-reporter-marker.txt"

    /** How many exit records the system keeps for the package and this reporter reads. */
    private const val EXIT_RECORD_COUNT = 5

    /** The longest the crash write may hold up the process before the previous handler takes over. */
    private const val CRASH_WRITE_BOUND_MS = 3_000L

    /** Installs the handler and starts the exit-reason write. Called once, from the application's attachBaseContext. */
    fun install(app: Application) {
        try {
            val handler = CrashHandler(
                sinks(app),
                { deviceInfo(app) },
                { Instant.now() },
                { block, timeoutMillis -> runBoundedOnOwnThread("breaker-crash-report", timeoutMillis, block) },
                CRASH_WRITE_BOUND_MS,
            )
            installUncaughtHandler { threadName, error, chainPrevious -> handler.handle(threadName, error, chainPrevious) }
        } catch (t: Throwable) {
            // Without the handler the app starts as it did before the reporter existed.
        }
        try {
            OneShotBackground("breaker-exit-reasons").submit { writeExitReasons(app) }
        } catch (t: Throwable) {
            // The exit reasons are read on the next launch, so a missed start loses only this launch's copy.
        }
    }

    /** The two places a report goes: the app's external files folder (or its internal folder), and public Downloads. */
    private fun sinks(app: Application): List<CrashSink> = listOf(
        CrashSink { name, text -> writeFile(app.getExternalFilesDir(null) ?: app.filesDir, name, text) },
        CrashSink { name, text -> writeDownload(app, name, text) },
    )

    private fun writeFile(dir: File, name: String, text: String): Boolean {
        File(dir, name).writeText(text, Charsets.UTF_8)
        return true
    }

    /** Inserts a text file into public Downloads. Own files need no storage permission on API 29 and later. */
    private fun writeDownload(app: Application, name: String, text: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, DOWNLOAD_FOLDER)
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        val out = resolver.openOutputStream(uri) ?: return false
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return true
    }

    /** The facts about the app and the device that a report carries. */
    private fun deviceInfo(app: Application): CrashDeviceInfo {
        val pkg = app.packageManager.getPackageInfo(app.packageName, 0)
        val am = app.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mem)
        return CrashDeviceInfo(
            processName = Application.getProcessName() ?: "",
            appVersionName = pkg.versionName ?: "",
            appVersionCode = pkg.longVersionCode,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
            sdkInt = Build.VERSION.SDK_INT,
            release = Build.VERSION.RELEASE,
            abis = Build.SUPPORTED_ABIS.toList(),
            availMemBytes = mem.availMem,
            totalMemBytes = mem.totalMem,
            lowMemory = mem.lowMemory,
            pageSizeBytes = Os.sysconf(OsConstants._SC_PAGESIZE),
        )
    }

    /** The exit history the system keeps for this package. Native crashes and ANRs carry their trace stream. */
    internal fun exitRecords(app: Application): List<ExitRecord> {
        val am = app.getSystemService(ActivityManager::class.java)
        return am.getHistoricalProcessExitReasons(app.packageName, 0, EXIT_RECORD_COUNT).map { info ->
            val wantsTrace = info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || info.reason == ApplicationExitInfo.REASON_ANR
            ExitRecord(
                reason = info.reason,
                reasonName = reasonName(info.reason),
                status = info.status,
                importance = info.importance,
                description = info.description,
                timestampMillis = info.timestamp,
                pssKb = info.pss,
                rssKb = info.rss,
                trace = if (wantsTrace) info.traceInputStream else null,
            )
        }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "REASON_UNKNOWN"
        ApplicationExitInfo.REASON_EXIT_SELF -> "REASON_EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "REASON_SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "REASON_CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "REASON_ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "REASON_INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "REASON_PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "REASON_EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "REASON_USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "REASON_USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "REASON_DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "REASON_OTHER"
        else -> "REASON_$reason"
    }

    /** Keeps the marker in a small file of the app's internal folder. A missing or unreadable file reads as zero. */
    private class FileMarker(private val file: File) : ExitMarker {
        override fun read(): Long = try {
            file.readText().trim().toLong()
        } catch (t: Throwable) {
            0L
        }

        override fun write(value: Long): Boolean {
            file.writeText(value.toString(), Charsets.UTF_8)
            return true
        }
    }

    private fun writeExitReasons(app: Application) {
        try {
            val writer = ExitReasonWriter(sinks(app), FileMarker(File(app.filesDir, MARKER_FILE)), { Instant.now() })
            writer.writeNew(exitRecords(app))
        } catch (t: Throwable) {
            // A failed exit-reason write is retried on the next launch, because the marker is not moved.
        }
    }
}
