package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.core.model.DictationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Idle wake listening (ADR-056) and the microphone sharing rule (F37): a taken or refused microphone waits for 30 free seconds. */
class WakeListeningYieldTest {
    @Test
    fun `a taken idle microphone stops and waits for thirty seconds of a free microphone`() {
        val rig = WakeRig().armed()
        rig.wake.onMicEnded(MicSourceException("taken", reason = MicSourceException.Reason.MICROPHONE_TAKEN))
        rig.settle()
        assertEquals("a taken idle microphone was not stopped", 1, rig.mic.stops)
        assertEquals("the release watcher was not started", 1, rig.watcher.starts)
        rig.wake.nudge()
        rig.settle()
        assertEquals("idle listening came back while the microphone was taken", 1, rig.mic.starts)
        rig.watcher.reportFree()
        rig.delayed.advance(WAKE_FREE_FOR_MS - 1)
        rig.settle()
        assertEquals("idle listening came back before thirty seconds", 1, rig.mic.starts)
        rig.delayed.advance(1)
        rig.settle()
        assertEquals("idle listening did not come back after thirty free seconds", 2, rig.mic.starts)
        assertEquals("the release watcher was not stopped after the wait", 1, rig.watcher.stops)
    }

    @Test
    fun `a new free reading restarts the thirty second count`() {
        val rig = WakeRig().armed()
        rig.wake.onMicEnded(MicSourceException("taken", reason = MicSourceException.Reason.MICROPHONE_TAKEN))
        rig.settle()
        rig.watcher.reportFree()
        rig.delayed.advance(20_000)
        rig.watcher.reportFree()
        rig.delayed.advance(20_000)
        rig.settle()
        assertEquals("the count did not restart at the second free reading", 1, rig.mic.starts)
        rig.delayed.advance(10_000)
        rig.settle()
        assertEquals("idle listening did not come back thirty seconds after the last free reading", 2, rig.mic.starts)
    }

    @Test
    fun `an idle microphone that cannot open waits the same way`() {
        val rig = WakeRig()
        rig.mic.startError = MicSourceException("busy", reason = MicSourceException.Reason.MICROPHONE_TAKEN)
        rig.armed()
        assertEquals("a refused start did not start the release watcher", 1, rig.watcher.starts)
        assertFalse("a refused start left the idle detector listening", rig.idleTrigger().isListening)
        rig.wake.nudge()
        rig.settle()
        assertEquals("a refused start was tried again at once", 1, rig.mic.starts)
    }

    @Test
    fun `a take cut by a taken microphone waits before idle listening starts again`() {
        val rig = WakeRig().armed()
        rig.background.submit { rig.port.begin() }
        rig.settle()
        rig.wake.yieldForTake()
        rig.take.sessionState = DictationState.IDLE
        rig.background.submit { rig.port.resetAfterTaken() }
        rig.settle()
        assertEquals("idle listening came back at once after a taken take", 1, rig.mic.starts)
        rig.watcher.reportFree()
        rig.delayed.advance(WAKE_FREE_FOR_MS)
        rig.settle()
        assertEquals("idle listening did not come back after the wait", 2, rig.mic.starts)
    }

    @Test
    fun `switching off during the wait ends it and switching on listens at once`() {
        val rig = WakeRig().armed()
        rig.wake.onMicEnded(MicSourceException("taken", reason = MicSourceException.Reason.MICROPHONE_TAKEN))
        rig.settle()
        rig.watcher.reportFree()
        rig.wake.onArmedChanged(false)
        rig.settle()
        assertEquals("switching off did not stop the release watcher", 1, rig.watcher.stops)
        assertEquals("switching off left the count running", 0, rig.delayed.live())
        rig.wake.onArmedChanged(true)
        rig.settle()
        assertEquals("switching on again did not listen at once", 2, rig.mic.starts)
    }

    @Test
    fun `an end reported by an earlier idle start is ignored`() {
        val rig = WakeRig().armed()
        rig.switchOn = { false }
        rig.wake.nudge()
        rig.settle()
        rig.switchOn = { true }
        rig.wake.nudge()
        // The first start's capture reports its end only now, after the restart was queued.
        rig.wake.onMicEnded(IllegalStateException("old capture"))
        rig.settle()
        assertEquals("the end of an earlier start made idle listening wait", 0, rig.watcher.starts)
        assertEquals("idle listening is not running again", 2, rig.mic.starts)
    }

    @Test
    fun `an end with no failure is a stop and changes nothing`() {
        val rig = WakeRig().armed()
        rig.wake.onMicEnded(null)
        rig.settle()
        assertEquals("a plain stop end made idle listening wait", 0, rig.watcher.starts)
        assertEquals("a plain stop end stopped idle listening", 0, rig.mic.stops)
    }
}
