package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicReleaseWatcher
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.HomeControl
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Home mic's busy face follows the microphone (ADR-037, issue #279): a Home begin refused as taken
 * shows the busy face, and when the release watcher reports the microphone free the Home mic goes back
 * to ARMED by itself, with no tap. While the watcher stays silent (another app still holds the
 * microphone) the face stays busy.
 *
 * The other watcher tests drive the tile's take-yield controller directly; this one drives the whole
 * Home path the person sees: the REAL [HomeTakeWiring] over the REAL [MicBusyPortForwarder] over the
 * REAL [TakeYieldController], so the free answer has to travel controller -> busy listener -> Home
 * re-push -> mic face. Only the watcher, the take and the mic are fakes.
 */
internal class HomeMicFaceReleaseTest {

    /** A [MicReleaseWatcher] the test drives by hand; it counts every start and every stop. */
    private class HandWatcher : MicReleaseWatcher {
        var starts = 0
        var stops = 0
        var free: (() -> Unit)? = null

        override fun start(onFree: () -> Unit) {
            starts += 1
            free = onFree
        }

        override fun stop() {
            stops += 1
            free = null
        }
    }

    /** The Home mic as a list of the faces the wiring pushed to it. */
    private class ReleaseFaceMic : HomeMicPort {
        val faces: MutableList<TileState> = ArrayList()
        override fun setState(state: TileState) { faces.add(state) }
        override fun setLevel(level: Float) {}
    }

    /** A Home that ignores its lines and looks; the face is watched on the mic. */
    private class QuietHome : HomeControl {
        override fun showLine(line: String?) {}
        override fun showRecording(recording: Boolean) {}
        override fun refresh() {}
    }

    private val log = ArrayList<String>()
    private val take = FakeHomeTake(CountingCommitter(), log)
    private val main = FakeMainPost()
    private val background = FakeBackground()
    private val notices = ArrayList<String?>()

    private class Built(val yield: TakeYieldController, val mic: ReleaseFaceMic, val wiring: HomeTakeWiring)

    /** The Home wiring, armed, over the real busy port and controller, with [watcher] as the release watcher. */
    private fun built(watcher: MicReleaseWatcher): Built {
        val controller = DictationServiceController(FakePermission(), FakeLauncher())
        val switch = ArmedSwitch(controller, MemoryOffStore())
        controller.setStateObserver { armed, reason -> switch.onStateChanged(armed, reason) }
        val yield = TakeYieldController(
            background = background,
            main = main,
            take = FakeHomeTake(CountingCommitter(), log),
            settle = TakeSettle(InMemoryHistoryStore(log), FakeTakenClipboard()),
            takenNotice = { notices.add(it) },
            pushState = { },
            onSettled = { },
            generation = { 0 },
        ).apply { releaseWatch = { watcher } }
        val mic = ReleaseFaceMic()
        val wiring = HomeTakeWiring(
            take = { take },
            history = { InMemoryHistoryStore(log) },
            clipboard = FakeTakenClipboard(),
            switch = switch,
            owner = TakeOwner(),
            busy = MicBusyPortForwarder(yield),
            background = background,
            main = main,
            modelReady = { true },
        )
        wiring.attach(QuietHome())
        wiring.installScreenMic(mic)
        switch.switchOn()
        assertEquals("app: home release: the Home mic starts armed", TileState.ARMED, mic.faces.last())
        return Built(yield, mic, wiring)
    }

    @Test
    fun `the Home mic busy face clears by itself when the watcher reports the microphone free`() {
        val watcher = HandWatcher()
        val built = built(watcher)
        take.beginResult = BeginResult.Taken
        built.wiring.onTap()
        assertEquals("app: home release: a refused begin shows the busy face", TileState.MIC_BUSY, built.mic.faces.last())
        assertEquals("app: home release: the busy face starts the watcher once", 1, watcher.starts)

        val before = built.mic.faces.size
        watcher.free?.invoke()   // the other app let go of the microphone; no tap
        assertEquals("app: home release: the free answer clears the shared flag", false, built.yield.micBusy.get())
        assertEquals(
            "app: home release: the free answer must repaint the Home mic ARMED with no tap",
            listOf(TileState.ARMED),
            built.mic.faces.drop(before),
        )
        assertEquals("app: home release: the clear stops the watcher once", 1, watcher.stops)
        assertEquals("app: home release: the refused-open line is cleared", null, notices.last())
    }

    @Test
    fun `the Home mic keeps the busy face while the other app still holds the microphone`() {
        val watcher = HandWatcher()
        val built = built(watcher)
        take.beginResult = BeginResult.Taken
        built.wiring.onTap()
        assertEquals("app: home release: a refused begin shows the busy face", TileState.MIC_BUSY, built.mic.faces.last())
        // The watcher stays silent: the other app still records.
        assertEquals("app: home release: the face stays busy while the watcher is silent", TileState.MIC_BUSY, built.mic.faces.last())
        assertEquals("app: home release: the flag stays set", true, built.yield.micBusy.get())
        assertEquals("app: home release: the watcher is still running", 0, watcher.stops)
    }
}
