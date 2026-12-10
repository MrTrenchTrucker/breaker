package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

internal class ClearOnStartAudioTest {

    private var now: Long = 0L
    private val holder = ServerWaitHolder { now }

    /** A source that records its calls in order, and what the holder held when it was started. */
    private inner class RecordingSource : AudioSource {
        val events = mutableListOf<String>()
        var heldAtStart: Long? = null
        var listenerSeen: AudioListener? = null

        override fun start(listener: AudioListener) {
            events += "start"
            heldAtStart = holder.remainingMs()
            listenerSeen = listener
        }

        override fun stop() {
            events += "stop"
        }
    }

    @Test
    fun `start clears the stamp before the inner source starts`() {
        now = 0L
        holder.begin(10)
        val inner = RecordingSource()
        val source = ClearOnStartAudio(inner, holder)
        source.start(AudioListener { })
        assertNull("the inner source sees no stamp at its start", inner.heldAtStart)
        assertNull("the stamp is gone after the start", holder.remainingMs())
    }

    @Test
    fun `stop passes through and never clears`() {
        now = 0L
        holder.begin(10)
        val inner = RecordingSource()
        val source = ClearOnStartAudio(inner, holder)
        source.stop()
        assertEquals("stop is passed to the inner source", listOf("stop"), inner.events)
        assertEquals("a stop does not clear the stamp", 70_000L, holder.remainingMs())
    }

    @Test
    fun `the listener passes through unchanged`() {
        val inner = RecordingSource()
        val listener = AudioListener { }
        ClearOnStartAudio(inner, holder).start(listener)
        assertSame("the listener is the one given", listener, inner.listenerSeen)
    }
}
