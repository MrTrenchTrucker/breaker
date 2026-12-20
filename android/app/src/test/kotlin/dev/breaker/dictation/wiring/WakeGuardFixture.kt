package dev.breaker.dictation.wiring

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * The crash-loop fixture shared by the wake guard tests: a fake clock, a temp folder, a fake settings switch, a fake
 * previous-exit reason, a fake counter rename, and a fake log. Each [start] is one launch: a new guard over the same
 * folder, then its launch marker.
 */
abstract class WakeGuardFixture {

    @get:Rule
    val tmp = TemporaryFolder()

    internal val clockMillis: Long = 1_766_000_000_000L
    internal var voice: Boolean = true
    internal var offCalls: Int = 0
    internal var offError: IOException? = null
    internal var exitReason: Int? = null
    internal var exitVerdict: PreviousExit? = null
    internal var exitError: Exception? = null
    internal var renameError: IOException? = null
    internal val renamed: MutableList<Pair<String, String>> = ArrayList()
    internal val logged: MutableList<Pair<String, String>> = ArrayList()
    internal var launchTimer: FakeDelayedPost = FakeDelayedPost()

    internal fun newGuard(timer: DelayedPost = launchTimer, voiceOn: () -> Boolean = { voice }): WakeGuard = WakeGuard(
        dir = tmp.root,
        clock = { clockMillis },
        timer = timer,
        voiceOn = voiceOn,
        turnVoiceOff = {
            offCalls += 1
            offError?.let { throw it }
            voice = false
        },
        writeLog = { name, text -> logged.add(name to text) },
        previousExit = { _ ->
            exitError?.let { throw it }
            exitVerdict ?: exitReason?.let { PreviousExit.Recorded(it) } ?: PreviousExit.Unsupported
        },
        replaceCounter = { from, to ->
            renamed.add(from.name to to.name)
            renameError?.let { throw it }
            if (!from.renameTo(to)) throw IOException("rename failed")
        },
    )

    /** One launch: the check at the start, then the launch marker. Answers whether the check fired. */
    internal fun start(): Boolean {
        launchTimer = FakeDelayedPost()
        val guard = newGuard(launchTimer)
        val fired = guard.checkAtStart()
        guard.markLaunch()
        return fired
    }

    internal fun launchMarker(): File = File(tmp.root, WAKE_LAUNCH_MARKER)

    internal fun spotterMarker(): File = File(tmp.root, WAKE_INIT_MARKER)

    internal fun counterFile(): File = File(tmp.root, WAKE_EARLY_DEATHS_FILE)

    internal fun tracesWith(prefix: String): List<String> = logged.filter { it.first.startsWith(prefix) }.map { it.second }
}
