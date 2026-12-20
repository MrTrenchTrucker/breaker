package dev.breaker.dictation

import java.io.InputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/*
 * The part of the crash reporter that never touches Android: the text of a crash report and of an exit-reason
 * file, the writer that keeps each exit record to one file, and the handler that writes a report and then
 * chains. The Android shell in CrashReporter.kt supplies the sinks, the device facts, the bounded run and the
 * exit records, so this file runs on the JVM and is tested there with fake sinks. It names no thread type.
 */

/** Facts about the app and the device that a report carries. The shell reads them once for each report. */
data class CrashDeviceInfo(
    val processName: String,
    val appVersionName: String,
    val appVersionCode: Long,
    val manufacturer: String,
    val model: String,
    val device: String,
    val sdkInt: Int,
    val release: String,
    val abis: List<String>,
    val availMemBytes: Long,
    val totalMemBytes: Long,
    val lowMemory: Boolean,
    val pageSizeBytes: Long,
)

/** One place a report file can go. A sink returns true when it took the file; it may also throw. */
fun interface CrashSink {
    fun write(fileName: String, text: String): Boolean
}

/** One exit record of the process, copied from the system's exit history by the shell. */
class ExitRecord(
    val reason: Int,
    val reasonName: String,
    val status: Int,
    val importance: Int,
    val description: String?,
    val timestampMillis: Long,
    val pssKb: Long,
    val rssKb: Long,
    val trace: InputStream?,
)

/** The text formats of the reports, and the reader of a trace stream. */
object CrashText {

    /** The first line of every report, so the file can be recognised. */
    const val TITLE = "Breaker crash report"

    /** The most trace bytes an exit record keeps. A longer trace is cut at this point and marked as cut. */
    const val TRACE_LIMIT_BYTES = 65_536

    private val fileStampFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
    private val utcFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    /** The UTC stamp used in file names, for example 20261219-023000. */
    fun fileStamp(at: Instant): String = fileStampFormat.format(at)

    /** A crash report: the title, the UTC time, the thread, the device facts, and the exception with its causes. */
    fun report(at: Instant, threadName: String, error: Throwable, info: CrashDeviceInfo): String {
        val out = StringBuilder()
        out.append(TITLE).append('\n')
        out.append("time_utc: ").append(utcFormat.format(at)).append('\n')
        out.append("thread: ").append(threadName).append('\n')
        out.append(deviceLines(info))
        out.append("\nexception:\n").append(stackText(error)).append('\n')
        return out.toString()
    }

    /** The exit-reason file: the title, the UTC time, and one block for each record, with any trace cut at the limit. */
    fun exitReasons(at: Instant, records: List<ExitRecord>): String {
        val out = StringBuilder()
        out.append(TITLE).append(" (process exit reasons)\n")
        out.append("time_utc: ").append(utcFormat.format(at)).append('\n')
        for (r in records) {
            out.append("\nreason: ").append(r.reason).append(' ').append(r.reasonName).append('\n')
            out.append("timestamp_ms: ").append(r.timestampMillis).append('\n')
            out.append("status: ").append(r.status).append('\n')
            out.append("importance: ").append(r.importance).append('\n')
            out.append("pss_kb: ").append(r.pssKb).append('\n')
            out.append("rss_kb: ").append(r.rssKb).append('\n')
            out.append("description: ").append(r.description ?: "").append('\n')
            val trace = readTrace(r.trace)
            if (trace != null) out.append("trace:\n").append(trace).append('\n')
        }
        return out.toString()
    }

    /** Reads at most [limit] bytes of a trace and closes the stream. A trace longer than that is marked as cut. */
    fun readTrace(stream: InputStream?, limit: Int = TRACE_LIMIT_BYTES): String? {
        if (stream == null) return null
        return try {
            stream.use { input ->
                val buffer = ByteArray(limit)
                var filled = 0
                while (filled < limit) {
                    val n = input.read(buffer, filled, limit - filled)
                    if (n < 0) break
                    filled += n
                }
                val cut = filled == limit && input.read() >= 0
                val text = String(buffer, 0, filled, Charsets.UTF_8)
                if (cut) "$text\n[trace truncated at $limit bytes]" else text
            }
        } catch (t: Throwable) {
            "trace unreadable: ${t.javaClass.name}"
        }
    }

    private fun deviceLines(info: CrashDeviceInfo): String = buildString {
        append("process: ").append(info.processName).append('\n')
        append("app_version_name: ").append(info.appVersionName).append('\n')
        append("app_version_code: ").append(info.appVersionCode).append('\n')
        append("manufacturer: ").append(info.manufacturer).append('\n')
        append("model: ").append(info.model).append('\n')
        append("device: ").append(info.device).append('\n')
        append("sdk_int: ").append(info.sdkInt).append('\n')
        append("release: ").append(info.release).append('\n')
        append("abis: ").append(info.abis.joinToString(",")).append('\n')
        append("mem_avail_bytes: ").append(info.availMemBytes).append('\n')
        append("mem_total_bytes: ").append(info.totalMemBytes).append('\n')
        append("low_memory: ").append(info.lowMemory).append('\n')
        append("page_size_bytes: ").append(info.pageSizeBytes).append('\n')
    }

    /** The stack with its causes. A throwable that refuses to be printed is named by its type instead. */
    private fun stackText(error: Throwable): String = try {
        error.stackTraceToString()
    } catch (t: Throwable) {
        "unreadable: ${error.javaClass.name}\n"
    }
}

/**
 * Writes one report for an uncaught exception to every sink, then hands the exception to the handler installed
 * before this one, so the process ends as it would have without the reporter. The writing goes through
 * [runBounded], which waits at most [boundMillis] for it: a sink that does not return cannot keep the process
 * alive, and the chain runs after the wait in every case.
 */
class CrashHandler(
    private val sinks: List<CrashSink>,
    private val deviceInfo: () -> CrashDeviceInfo,
    private val clock: () -> Instant,
    private val runBounded: (block: () -> Unit, timeoutMillis: Long) -> Unit,
    private val boundMillis: Long = 3_000L,
) {

    /** Called for an uncaught exception. [chainPrevious] hands the exception to the handler installed before this one. */
    fun handle(threadName: String, error: Throwable, chainPrevious: () -> Unit) {
        try {
            runBounded({ writeAll(threadName, error) }, boundMillis)
        } catch (t: Throwable) {
            // The report is lost in this case; the crash reaches the previous handler below.
        }
        chainPrevious()
    }

    /** Runs inside the bounded run. Nothing thrown here may escape, so every step is caught. */
    private fun writeAll(threadName: String, error: Throwable) {
        try {
            val at = clock()
            val text = try {
                CrashText.report(at, threadName, error, deviceInfo())
            } catch (t: Throwable) {
                fallbackText(at, threadName, error)
            }
            val name = "crash-${CrashText.fileStamp(at)}.txt"
            for (sink in sinks) {
                try { sink.write(name, text) } catch (t: Throwable) { /* the other sinks run */ }
            }
        } catch (t: Throwable) {
            // Nothing more can be written; the crash reaches the previous handler.
        }
    }

    private fun fallbackText(at: Instant, threadName: String, error: Throwable): String =
        "${CrashText.TITLE}\ntime_utc: ${CrashText.fileStamp(at)}\nthread: $threadName\n" +
            "report text failed for the thrown type ${error.javaClass.name}\n"
}

/** Keeps the time, in milliseconds, of the newest exit record written so far. Zero means that no record has been written. */
interface ExitMarker {
    fun read(): Long
    fun write(value: Long): Boolean
}

/** Writes the exit records that are newer than the marker to every sink, then moves the marker to the newest of them. */
class ExitReasonWriter(
    private val sinks: List<CrashSink>,
    private val marker: ExitMarker,
    private val clock: () -> Instant,
) {

    /** Returns how many sinks took the exit-reason file. Zero when no record is newer than the marker. */
    fun writeNew(records: List<ExitRecord>): Int {
        try {
            val last = marker.read()
            val (fresh, older) = records.partition { it.timestampMillis > last }
            older.forEach { closeQuietly(it.trace) }
            if (fresh.isEmpty()) return 0
            val at = clock()
            val name = "exit-reasons-${CrashText.fileStamp(at)}.txt"
            val text = CrashText.exitReasons(at, fresh)
            var taken = 0
            for (sink in sinks) {
                try { if (sink.write(name, text)) taken++ } catch (t: Throwable) { /* the other sinks run */ }
            }
            if (taken > 0) marker.write(fresh.maxOf { it.timestampMillis })
            return taken
        } catch (t: Throwable) {
            return 0
        }
    }

    private fun closeQuietly(stream: InputStream?) {
        try {
            stream?.close()
        } catch (t: Throwable) {
            // A stream that will not close is left to the garbage collector.
        }
    }
}
