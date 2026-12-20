package dev.breaker.dictation.wiring

import dev.breaker.dictation.CrashText
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant

/** How long a started spotter must run before its start counts as survived; the spotter marker is removed then. */
internal const val WAKE_SURVIVE_MS: Long = 8_000L

/** How long a launch must run before it counts as survived; its launch marker is removed then and the count resets. */
internal const val LAUNCH_SURVIVE_SECONDS: Long = 15L

/** How many early deaths in a row fire the guard alone; one early death fires it only with the spotter marker set. */
internal const val EARLY_DEATHS_TO_FIRE: Int = 2

/** The name of the spotter marker file, kept in the files folder. */
internal const val WAKE_INIT_MARKER: String = "wake-init.pending"

/** The name of the launch marker file, kept in the files folder. */
internal const val WAKE_LAUNCH_MARKER: String = "wake-launch.pending"

/** The name of the file that counts early deaths in a row, kept in the files folder. */
internal const val WAKE_EARLY_DEATHS_FILE: String = "wake-early-deaths.txt"

/** The temp file the count is written to before it is renamed over the count file. */
internal const val WAKE_EARLY_DEATHS_TEMP: String = "wake-early-deaths.txt.tmp"

/** The file that holds the notice until the launcher has shown it once. */
internal const val WAKE_NOTICE_PENDING: String = "wake-notice-pending.txt"

/** The one notice shown after the guard turned Voice control off. */
internal const val WAKE_GUARD_NOTICE: String =
    "Voice control is turned off because it stopped the app on repeated starts. You can turn it on again."

/** The trigger the log line names when the spotter marker is there after one early death. */
internal const val TRIGGER_SPOTTER: String = "spotter marker"

/** The trigger the log line names when early deaths reached the threshold in a row. */
internal const val TRIGGER_EARLY_DEATHS: String = "two early deaths"

/** A marker file holds the clock time as thirteen digits; anything else is a partial write. */
private val CLOCK_TEXT = Regex("[0-9]{13}")

/** Keeps the marker for a spotter start that has not survived its survive time. */
internal interface WakeMarker {
    fun markPending()
    fun markSurvived()
    fun markSurvivedAfter(ms: Long, stillCurrent: () -> Boolean)
}

/** The marker of a caller that keeps none. */
internal object NoWakeMarker : WakeMarker {
    override fun markPending() = Unit
    override fun markSurvived() = Unit
    override fun markSurvivedAfter(ms: Long, stillCurrent: () -> Boolean) = Unit
}

/** The marker the app registers at start; WakeListening reads it at each spotter start. */
internal object WakeMarkerSlot {
    var current: WakeMarker = NoWakeMarker
}

/**
 * The crash-loop breaker of the keyword spotter and of the launch. Each marker is a file with the time, written
 * and synced before the thing it guards: the native code can stop the process where no Java handler runs, so the
 * file is the record that is left. The spotter marker is written before the spotter is created and removed after
 * [WAKE_SURVIVE_MS]. The launch marker is written at the start of the launch and removed after
 * [LAUNCH_SURVIVE_SECONDS], and that survival resets the count of early deaths in a row.
 *
 * [checkAtStart] runs before anything can arm listening. While Voice control is off it counts nothing and keeps
 * no markers. While it is on, a launch marker found there means the last launch ended before its survive time.
 * That end counts as an early death only when the system reports a crash or a signal kill for the process
 * (see [COUNTED_EXIT_REASONS]); a user close or a system stop breaks the run and counts nothing. The guard fires
 * when the count reaches [EARLY_DEATHS_TO_FIRE], or when the count is one and the spotter marker is there. Firing
 * turns Voice control off, logs one line that names the trigger, and writes the notice file, which the launcher
 * shows once. Markers and the count are written through a temp file that is synced and then renamed over the count.
 */
internal class WakeGuard(
    private val dir: File,
    private val clock: () -> Long,
    private val timer: DelayedPost,
    private val voiceOn: () -> Boolean,
    private val turnVoiceOff: () -> Unit,
    private val writeLog: (String, String) -> Unit,
    private val previousExit: (Long?) -> PreviousExit = { PreviousExit.Unsupported },
    private val replaceCounter: (File, File) -> Unit = { from, to -> renameFile(from, to) },
) : WakeMarker {

    private val spotter: File get() = File(dir, WAKE_INIT_MARKER)
    private val launch: File get() = File(dir, WAKE_LAUNCH_MARKER)
    private val deaths: File get() = File(dir, WAKE_EARLY_DEATHS_FILE)

    override fun markPending() = writeSynced(spotter, clock().toString())

    override fun markSurvived() {
        spotter.delete()
    }

    /** Removes the spotter marker [ms] later, unless [stillCurrent] says a later start has been made since. */
    override fun markSurvivedAfter(ms: Long, stillCurrent: () -> Boolean) {
        try {
            timer.postDelayed(ms) { if (stillCurrent()) markSurvived() }
        } catch (e: RuntimeException) {
            // No timer: the marker stays, and the next start reads it as a stop.
        }
    }

    /**
     * Writes the launch marker when Voice control is on, and removes it after the survive time, with the count of
     * early deaths reset to zero at that point. A timer that cannot be queued leaves the marker, so the next start
     * counts this launch as an early death.
     */
    fun markLaunch() {
        if (readVoice() != true) return
        writeSynced(launch, clock().toString())
        try {
            timer.postDelayed(LAUNCH_SURVIVE_SECONDS * 1_000L) {
                launch.delete()
                writeDeaths(0)
            }
        } catch (e: RuntimeException) {
            // No timer: the marker stays, and the next start reads this launch as an early death.
        }
    }

    /**
     * Answers true when this call turned Voice control off. A settings write that fails keeps the markers and the
     * count, so the next start checks again, and shows no notice, because the switch did not change. A count write
     * that fails keeps the launch marker for this check; the start's own launch marker then replaces it.
     */
    fun checkAtStart(): Boolean {
        val voice: Boolean = readVoice() ?: return false
        if (!voice) {
            consumeMarkers()
            deleteDeaths()
            return false
        }
        val launchLive: Boolean = liveMarker(launch, "launch")
        val spotterLive: Boolean = liveMarker(spotter, "spotter")
        val launchedAt: Long? = if (launchLive) markerTime(launch) else null
        val exit: PreviousExit = previousExitVerdict(launchedAt)
        val counts: Boolean? = exitCounts(exit)
        if (launchLive && counts == null) {
            trace("exit", "no early death counted: ${(exit as? PreviousExit.Unrecorded)?.why.orEmpty()}\n")
        }
        val before: Int = readDeaths()
        val count: Int = when {
            launchLive && counts == true -> before + 1
            launchLive && counts == false -> 0
            else -> before
        }
        val trigger: String? = when {
            count >= EARLY_DEATHS_TO_FIRE -> TRIGGER_EARLY_DEATHS
            count == 1 && spotterLive && counts == true -> TRIGGER_SPOTTER
            else -> null
        }
        if (trigger == null) {
            if (!writeDeaths(count)) return false
            consumeMarkers()
            return false
        }
        return fire(trigger)
    }

    private fun fire(trigger: String): Boolean {
        try {
            turnVoiceOff()
        } catch (e: Exception) {
            return false
        }
        consumeMarkers()
        deleteDeaths()
        try {
            writeLog("wake-guard-${CrashText.fileStamp(Instant.ofEpochMilli(clock()))}.txt", "voice control turned off after a native stop; trigger: $trigger\n")
        } catch (e: Exception) {
            // The switch is off; a failed log line changes nothing else.
        }
        writeNotice()
        return true
    }

    /** Whether the marker is a whole clock time. A partial marker is removed and traced, and counts as no marker. */
    private fun liveMarker(file: File, name: String): Boolean {
        if (!file.exists()) return false
        val text: String = try {
            file.readText(Charsets.UTF_8).trim()
        } catch (e: Exception) {
            ""
        }
        if (CLOCK_TEXT.matches(text)) return true
        file.delete()
        trace("marker", "partial marker removed: $name\n")
        return false
    }

    /** True when the previous process ended in a counted way, or when the system gave no reason (below API 30). */
    private fun previousExitVerdict(launchedAt: Long?): PreviousExit = try {
        previousExit(launchedAt)
    } catch (e: Exception) {
        PreviousExit.Unrecorded("lookup failed: ${e.javaClass.simpleName}")
    }

    /** Whether the previous launch counts as an early death; null when no record says, so the death counts nothing. */
    private fun exitCounts(exit: PreviousExit): Boolean? = when (exit) {
        PreviousExit.Unsupported -> true
        is PreviousExit.Recorded -> exit.reason in COUNTED_EXIT_REASONS
        is PreviousExit.Unrecorded -> null
    }

    private fun markerTime(file: File): Long? = try {
        file.readText(Charsets.UTF_8).trim().toLongOrNull()
    } catch (e: Exception) {
        null
    }

    private fun writeNotice() {
        try {
            writeSynced(File(dir, WAKE_NOTICE_PENDING), WAKE_GUARD_NOTICE)
        } catch (e: Exception) {
            trace("notice", "notice could not be written: ${e.javaClass.simpleName}\n")
        }
    }

    private fun writeSynced(file: File, text: String) {
        FileOutputStream(file).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    private fun consumeMarkers() {
        spotter.delete()
        launch.delete()
    }

    private fun deleteDeaths() {
        deaths.delete()
    }

    /** The stored count. A missing count is zero; an unreadable one counts as one and is traced. */
    private fun readDeaths(): Int {
        if (!deaths.exists()) return 0
        val value: Int? = try {
            deaths.readText(Charsets.UTF_8).trim().toIntOrNull()
        } catch (e: Exception) {
            null
        }
        if (value != null && value >= 0) return value
        trace("count", "early death count could not be read, counted as one\n")
        return 1
    }

    /** Writes the count to a synced temp file and renames it over the count. Answers false when the write failed. */
    private fun writeDeaths(value: Int): Boolean {
        val temp = File(dir, WAKE_EARLY_DEATHS_TEMP)
        try {
            writeSynced(temp, value.toString())
            replaceCounter(temp, deaths)
            return true
        } catch (e: Exception) {
            trace("count", "early death count could not be written: ${e.javaClass.simpleName}\n")
            return false
        }
    }

    /** The Voice flag, or null when the read throws. A failed read is traced, and it changes no marker and no count. */
    private fun readVoice(): Boolean? = try {
        voiceOn()
    } catch (e: Exception) {
        trace("read", "voice control could not be read at start: ${e.javaClass.simpleName}\n")
        null
    }

    /** One trace file per event, named by kind and clock stamp. A failed trace changes nothing else. */
    private fun trace(kind: String, text: String) {
        try {
            writeLog("wake-guard-$kind-${CrashText.fileStamp(Instant.ofEpochMilli(clock()))}.txt", text)
        } catch (e: Exception) {
            // The trace itself failed; nothing else changes.
        }
    }
}

private fun renameFile(from: File, to: File) {
    if (!from.renameTo(to)) throw IOException("rename failed")
}
