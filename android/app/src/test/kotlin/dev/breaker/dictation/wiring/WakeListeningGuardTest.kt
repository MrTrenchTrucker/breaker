package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.stt.ondevice.FedWordStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A marker that keeps its flag, writes each change to the shared log, and runs its survive timer on [timers]. */
private class RecordingMarker(private val log: MutableList<String>, private val timers: FakeDelayedPost) : WakeMarker {
    var pending: Boolean = false
        private set

    override fun markPending() {
        pending = true
        log.add("marker pending")
    }

    override fun markSurvived() {
        pending = false
        log.add("marker cleared")
    }

    override fun markSurvivedAfter(ms: Long, stillCurrent: () -> Boolean) {
        timers.postDelayed(ms) { if (stillCurrent()) markSurvived() }
    }
}

/** Idle listening over the real phrase handler and the fake queues, with the spotter and the microphone logged in order. */
private class GuardRig(
    micStartError: RuntimeException? = null,
    spotterAnswers: Boolean = true,
) {
    val log: MutableList<String> = ArrayList()
    val markerTimer = FakeDelayedPost()
    val marker = RecordingMarker(log, markerTimer)
    val background = ManualBackground()
    val main = ManualMain()
    val delayed = FakeDelayedPost()
    val watcher = WakeFakeWatcher()

    private val streams = object : PhraseStreamSource {
        override fun newStream(): FedWordStream? {
            log.add("spotter created")
            return if (spotterAnswers) PhraseFakeWordStream() else null
        }
    }

    private val mic = object : AudioSource {
        override fun start(listener: AudioListener) {
            log.add("mic start")
            micStartError?.let { throw it }
        }

        override fun stop() {
            log.add("mic stop")
        }
    }

    private val handler = PhraseSendHandler(background, main, streams) { _ -> PhraseFakeTrigger() }

    val wake = WakeListening(
        handler = handler,
        mic = mic,
        switchOn = { true },
        takeIdle = { true },
        background = background,
        main = main,
        delayed = delayed,
        watcher = { watcher },
        onWake = { log.add("wake") },
        marker = { marker },
    ).also { handler.idleGate = it }

    /** Runs the take worker and main until both are empty. */
    fun settle() {
        var passes = 0
        while (background.pending > 0 || main.pending > 0) {
            passes += 1
            check(passes < 100) { "app: the guard rig did not settle" }
            background.runAll()
            main.drain()
        }
    }

    /** Switches idle listening on and runs it to its settled state. */
    fun arm(): GuardRig {
        wake.onArmedChanged(true)
        settle()
        return this
    }
}

/** The marker of the idle spotter start: written before the spotter exists, cleared when the start fails or survives. */
class WakeListeningGuardTest {

    @Test
    fun `the marker is written before the keyword spotter is created`() {
        val rig = GuardRig().arm()
        assertEquals(listOf("marker pending", "spotter created", "mic start"), rig.log)
        assertTrue(rig.marker.pending)
    }

    @Test
    fun `a spotter that stays up for the survive time clears the marker`() {
        val rig = GuardRig().arm()
        rig.markerTimer.advance(WAKE_SURVIVE_MS - 1)
        assertTrue(rig.marker.pending)
        rig.markerTimer.advance(1)
        assertFalse(rig.marker.pending)
    }

    @Test
    fun `a survive timer of an earlier start leaves the marker of a later start`() {
        val rig = GuardRig().arm()
        rig.markerTimer.advance(4_000)
        rig.wake.onArmedChanged(false)
        rig.settle()
        rig.wake.onArmedChanged(true)
        rig.settle()
        rig.markerTimer.advance(WAKE_SURVIVE_MS - 4_000)
        assertTrue(rig.marker.pending)
        rig.markerTimer.advance(4_000)
        assertFalse(rig.marker.pending)
    }

    @Test
    fun `an exception while the microphone starts clears the marker`() {
        val rig = GuardRig(micStartError = IllegalStateException("microphone busy")).arm()
        assertFalse(rig.marker.pending)
        assertEquals(listOf("marker pending", "spotter created", "mic start", "marker cleared"), rig.log)
    }

    @Test
    fun `a spotter that cannot be created clears the marker`() {
        val rig = GuardRig(spotterAnswers = false).arm()
        assertFalse(rig.marker.pending)
        assertEquals(listOf("marker pending", "spotter created", "marker cleared"), rig.log)
    }
}
