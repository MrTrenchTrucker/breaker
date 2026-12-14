package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The idle run of the phrase handler (ADR-056): it is the one owner of both detector runs. */
class PhraseSendHandlerIdleTest {

    private class Rig(answers: Boolean = true) {
        val background = ManualBackground()
        val main = ManualMain()
        val streams = PhraseFakeStreams(answers)
        val triggers: MutableList<PhraseFakeTrigger> = ArrayList()
        var startError: RuntimeException? = null
        val handler = PhraseSendHandler(background, main, streams) { _ ->
            PhraseFakeTrigger().also { it.startError = startError; triggers.add(it) }
        }
    }

    @Test
    fun `an idle run starts its own detector and offers its own stream`() {
        val rig = Rig()
        assertTrue("the idle run did not start", rig.handler.startIdle {})
        assertTrue("the idle detector is not listening", rig.triggers.single().isListening)
        assertEquals("the idle stream is not the stream the run was given", rig.streams.streams.single(), rig.handler.idleStream())
        assertNull("an idle run was offered as the take's stream", rig.handler.currentStream())
    }

    @Test
    fun `no idle run starts while a take runs`() {
        val rig = Rig()
        rig.handler.begun {}
        assertFalse("an idle run started during a take", rig.handler.startIdle {})
        assertEquals("a second detector was made during a take", 1, rig.triggers.size)
    }

    @Test
    fun `a take that begins stops the idle run`() {
        val rig = Rig()
        rig.handler.startIdle {}
        rig.handler.begun {}
        assertFalse("the idle detector still listens after a take began", rig.triggers.first().isListening)
        assertNull("the idle stream is still offered after a take began", rig.handler.idleStream())
    }

    @Test
    fun `a wake is acted on on the take worker after the idle run stopped`() {
        val rig = Rig()
        var listeningAtWake: Boolean? = null
        rig.handler.startIdle { listeningAtWake = rig.triggers.single().isListening }
        rig.triggers.single().say(PhraseEvent.Wake)
        assertNull("the wake ran on the detector thread", listeningAtWake)
        rig.background.runAll()
        assertEquals("the wake ran before the idle run stopped", false, listeningAtWake)
    }

    @Test
    fun `two wakes of one idle run reach the take worker as one`() {
        val rig = Rig()
        var wakes = 0
        rig.handler.startIdle { wakes += 1 }
        rig.triggers.single().say(PhraseEvent.Wake)
        rig.triggers.single().say(PhraseEvent.Wake)
        rig.background.runAll()
        assertEquals("a second wake of one idle run was acted on", 1, wakes)
    }

    @Test
    fun `without a stream or with a detector that will not start there is no idle run`() {
        assertFalse("an idle run started with no stream", Rig(answers = false).handler.startIdle {})
        val rig = Rig()
        rig.startError = IllegalStateException("engine refused")
        assertFalse("an idle run started with a refusing detector", rig.handler.startIdle {})
        assertNull("a refused idle run left its stream offered", rig.handler.idleStream())
    }

    @Test
    fun `stopping the idle run twice stops its detector once`() {
        val rig = Rig()
        rig.handler.startIdle {}
        rig.handler.stopIdle()
        rig.handler.stopIdle()
        assertEquals("the idle detector was not stopped exactly once", 1, rig.triggers.single().stops)
    }
}
