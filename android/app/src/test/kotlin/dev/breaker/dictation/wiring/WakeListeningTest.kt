package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.model.PhraseEvent
import dev.breaker.dictation.core.model.VoiceSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Idle wake listening (ADR-056): when it listens, what a wake does, and how a take pauses it. */
class WakeListeningTest {
    @Test
    fun `with the switch off an armed service opens no microphone`() {
        val rig = WakeRig()
        rig.switchOn = { false }
        rig.armed()
        assertEquals("idle listening opened the microphone with the switch off", 0, rig.mic.starts)
        assertEquals("idle listening started a detector with the switch off", 0, rig.triggers.size)
    }

    @Test
    fun `armed with the switch on and the model there starts one idle run`() {
        val rig = WakeRig().armed()
        rig.wake.nudge()
        rig.settle()
        assertEquals("idle listening did not open the microphone exactly once", 1, rig.mic.starts)
        assertEquals("idle listening did not start exactly one detector", 1, rig.triggers.size)
        assertTrue("the idle detector is not listening", rig.idleTrigger().isListening)
    }

    @Test
    fun `nothing listens before the service is armed`() {
        val rig = WakeRig()
        rig.wake.nudge()
        rig.settle()
        assertEquals("idle listening opened the microphone while the service was off", 0, rig.mic.starts)
    }

    @Test
    fun `without the keyword model idle listening opens no microphone`() {
        val rig = WakeRig(answers = false).armed()
        assertEquals("idle listening opened the microphone with no keyword model", 0, rig.mic.starts)
    }

    @Test
    fun `a switch read that throws opens no microphone`() {
        val rig = WakeRig()
        rig.switchOn = { throw IllegalStateException("settings file unreadable") }
        rig.armed()
        assertEquals("a throwing switch read opened the microphone", 0, rig.mic.starts)
    }

    @Test
    fun `switching the service off stops the idle microphone and the idle detector`() {
        val rig = WakeRig().armed()
        rig.wake.onArmedChanged(false)
        rig.settle()
        assertEquals("switching off did not stop the idle microphone", 1, rig.mic.stops)
        assertFalse("switching off left the idle detector listening", rig.idleTrigger().isListening)
        rig.wake.onArmedChanged(false)
        rig.settle()
        assertEquals("a second switch-off stopped the microphone again", 1, rig.mic.stops)
    }

    @Test
    fun `the switch turned off stops idle listening at the next check`() {
        val rig = WakeRig().armed()
        rig.switchOn = { false }
        rig.wake.nudge()
        rig.settle()
        assertEquals("the switch turned off did not stop the idle microphone", 1, rig.mic.stops)
    }

    @Test
    fun `a wake lets go of the microphone and stops the detector before the wake runs on main`() {
        val rig = WakeRig().armed()
        rig.idleTrigger().say(PhraseEvent.Wake)
        assertEquals("the wake ran on the detector thread", 0, rig.wakes)
        rig.settle()
        assertEquals("the wake did not run exactly once", 1, rig.wakes)
        assertEquals("the microphone was not let go before the wake", listOf("mic stop", "wake"), rig.log)
        assertEquals("the wake was posted before the microphone was let go", listOf(1), rig.micStopsAtPost)
        assertFalse("the idle detector still listens after a wake", rig.idleTrigger().isListening)
    }

    @Test
    fun `a second wake from the same idle run is dropped`() {
        val rig = WakeRig().armed()
        val trigger = rig.idleTrigger()
        trigger.say(PhraseEvent.Wake)
        trigger.say(PhraseEvent.Wake)
        rig.settle()
        assertEquals("a second wake of one idle run was acted on", 1, rig.wakes)
    }

    @Test
    fun `a send phrase heard while idle does nothing`() {
        val rig = WakeRig().armed()
        rig.idleTrigger().say(PhraseEvent.Send(10L))
        rig.settle()
        assertEquals("a send phrase woke the tile", 0, rig.wakes)
        assertEquals("a send phrase stopped idle listening", 0, rig.mic.stops)
    }

    @Test
    fun `a take begin stops idle listening before the take opens the microphone`() {
        val rig = WakeRig().armed()
        rig.take.calls.clear()
        rig.background.submit {
            rig.log.add("before begin")
            rig.port.begin()
            rig.log.add("after begin " + rig.take.calls.joinToString())
        }
        rig.settle()
        assertEquals(
            "the idle microphone was not let go before the take began",
            listOf("before begin", "mic stop", "after begin begin"),
            rig.log,
        )
        assertEquals("idle listening came back while the take records", 1, rig.mic.starts)
    }

    @Test
    fun `idle listening starts again when the take is over`() {
        val rig = WakeRig().armed()
        rig.background.submit { rig.port.begin() }
        rig.settle()
        rig.take.sessionState = DictationState.IDLE
        rig.background.submit { rig.port.cancel() }
        rig.settle()
        assertEquals("idle listening did not start again after the take", 2, rig.mic.starts)
        assertTrue("the idle detector did not start again after the take", rig.idleTrigger().isListening)
    }

    @Test
    fun `a take that ends by itself lets idle listening start again`() {
        val rig = WakeRig().armed()
        rig.background.submit { rig.port.begin() }
        rig.settle()
        assertEquals("app: idle listening came back while the take records", 1, rig.mic.starts)
        rig.take.sessionState = DictationState.IDLE
        rig.handler.onTakeEnded()
        rig.settle()
        assertEquals("app: idle listening did not start again when the take ended by itself", 2, rig.mic.starts)
    }

    @Test
    fun `the settings wrapper tells only a change of the voice control switch`() {
        val store = FakeSettingsStore()
        val told: MutableList<Boolean> = ArrayList()
        val wrapped = WakeSwitchSettingsStore(store) { told.add(it) }
        wrapped.save(AppSettings(formattingEnabled = !AppSettings().formattingEnabled))
        assertEquals("a save that kept the Voice control switch was told", emptyList<Boolean>(), told)
        wrapped.save(store.load().copy(wakeListening = true))
        wrapped.save(store.load().copy(wakeListening = false))
        assertEquals("the Voice control switch changes were not told in order", listOf(true, false), told)
        assertEquals("the wrapper did not save through", false, store.load().wakeListening)
    }

    @Test
    fun `the settings wrapper tells a change of the sensitivity level and a switch change separately`() {
        val store = FakeSettingsStore()
        val switches: MutableList<Boolean> = ArrayList()
        var levels = 0
        val wrapped = WakeSwitchSettingsStore(store, onSensitivityChanged = { levels += 1 }) { switches.add(it) }
        wrapped.save(store.load().copy(voiceSensitivity = VoiceSensitivity.HIGH))
        assertEquals("a level change is told once", 1, levels)
        assertEquals("a level change told the Voice control switch", emptyList<Boolean>(), switches)
        wrapped.save(store.load().copy(wakeListening = true))
        assertEquals("a switch change told the level", 1, levels)
        assertEquals("a switch change is told", listOf(true), switches)
    }

    @Test
    fun `a changed level restarts a running idle run and the new idle stream is made again`() {
        val rig = WakeRig().armed()
        assertEquals("idle listening did not start once", 1, rig.mic.starts)
        rig.wake.restart()
        rig.settle()
        assertEquals("the running idle microphone is let go", 1, rig.mic.stops)
        assertEquals("the idle microphone did not start again", 2, rig.mic.starts)
        assertEquals("the idle detector is made again", 2, rig.triggers.size)
        assertTrue("the new idle detector is not listening", rig.idleTrigger().isListening)
    }

    @Test
    fun `a restart with idle listening off starts nothing`() {
        val rig = WakeRig()
        rig.wake.restart()
        rig.settle()
        assertEquals("a restart opened the microphone with idle listening off", 0, rig.mic.starts)
    }
}
