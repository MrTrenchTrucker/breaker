package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * One Voice control switch gates idle wake listening and the spoken send (ADR-056). The switch is read again when
 * a wake is heard, so a wake heard after the switch went off starts no take.
 */
class WakeVoiceControlSwitchTest {
    @Test
    fun `a wake heard after the switch went off starts no take`() {
        val rig = WakeRig().armed()
        rig.idleTrigger().say(PhraseEvent.Wake)
        rig.switchOn = { false }
        rig.settle()
        assertEquals("app: a wake heard after Voice control went off started a take", 0, rig.wakes)
        assertEquals("app: the dropped wake did not let go of the idle microphone", 1, rig.mic.stops)
        assertFalse("app: the idle detector still listens after the dropped wake", rig.idleTrigger().isListening)
    }

    @Test
    fun `a wake heard when the switch read throws starts no take`() {
        val rig = WakeRig().armed()
        rig.idleTrigger().say(PhraseEvent.Wake)
        rig.switchOn = { throw IllegalStateException("settings file unreadable") }
        rig.settle()
        assertEquals("app: a wake started a take while the switch read threw", 0, rig.wakes)
    }

    @Test
    fun `after a dropped wake the switch turned on again listens again`() {
        val rig = WakeRig().armed()
        rig.idleTrigger().say(PhraseEvent.Wake)
        rig.switchOn = { false }
        rig.settle()
        rig.switchOn = { true }
        rig.wake.nudge()
        rig.settle()
        assertEquals("app: idle listening did not start again after the switch went on", 2, rig.mic.starts)
    }

    @Test
    fun `a wake heard with the switch on still starts one take`() {
        val rig = WakeRig().armed()
        rig.idleTrigger().say(PhraseEvent.Wake)
        rig.settle()
        assertEquals("app: a wake with Voice control on did not start exactly one take", 1, rig.wakes)
    }

    @Test
    fun `one switch gates idle listening and the spoken send of a take`() {
        val rig = WakeRig()
        rig.switchOn = { false }
        rig.handler.setVoiceControl { rig.switchOn() }
        rig.armed()
        rig.handler.begun {}
        assertEquals("app: idle listening opened the microphone with Voice control off", 0, rig.mic.starts)
        assertEquals("app: a take built a send detector with Voice control off", 0, rig.triggers.size)
        rig.switchOn = { true }
        rig.wake.nudge()
        rig.settle()
        rig.handler.stop()
        rig.handler.begun {}
        assertEquals("app: idle listening did not open the microphone with Voice control on", 1, rig.mic.starts)
        assertEquals("app: the idle run and the take each need one detector with Voice control on", 2, rig.triggers.size)
    }
}
