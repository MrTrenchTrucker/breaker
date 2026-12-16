package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.training.client.BeginResult
import dev.breaker.dictation.training.client.GuidedRecording
import dev.breaker.dictation.training.client.PhraseRecorder
import dev.breaker.dictation.training.client.SampleStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The microphone hook of a training sample: idle listening lets go before the source starts and comes back on every
 * way out, and a taken microphone makes it wait. Typed fakes only; not tried on a phone.
 */
class TrainingMicTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val events = mutableListOf<String>()

    private inner class Source(var failStart: Throwable? = null, var failStop: Throwable? = null) : AudioSource {
        override fun start(listener: AudioListener) {
            events += "source.start"
            failStart?.let { throw it }
        }

        override fun stop() {
            events += "source.stop"
            failStop?.let { throw it }
        }
    }

    private fun mic(source: Source = Source(), before: () -> Unit = { events += "pause" }) =
        TrainingMic(source, before, { events += "nudge" }, { events += "taken" })

    private val listener = AudioListener { }

    private fun taken() = MicSourceException("taken", null, MicSourceException.Reason.MICROPHONE_TAKEN)

    @Test
    fun `idle listening lets go before the source starts and comes back after it stops`() {
        val m = mic()
        m.start(listener)
        m.stop()
        assertEquals("app: a sample did not pause idle first and nudge last", listOf("pause", "source.start", "source.stop", "nudge"), events)
    }

    @Test
    fun `a source that fails to start is nudged once and the failure is rethrown`() {
        val failure = IllegalStateException("device")
        val m = mic(Source(failStart = failure))
        try {
            m.start(listener)
            throw AssertionError("app: the start failure was swallowed")
        } catch (thrown: IllegalStateException) {
            assertSame("app: another failure was thrown", failure, thrown)
        }
        assertEquals("app: a failed start did not nudge once", listOf("pause", "source.start", "nudge"), events)
        m.stop()
        assertEquals("app: a stop after a failed start nudged again", 1, events.count { it == "nudge" })
    }

    @Test
    fun `a start refused because the microphone is taken makes idle listening wait`() {
        val m = mic(Source(failStart = taken()))
        try {
            m.start(listener)
            throw AssertionError("app: the refused start was swallowed")
        } catch (thrown: MicSourceException) {
            assertEquals("app: the reason changed", MicSourceException.Reason.MICROPHONE_TAKEN, thrown.reason)
        }
        assertEquals("app: a taken microphone did not wait", listOf("pause", "source.start", "taken"), events)
    }

    @Test
    fun `a device failure on start is a nudge and not a wait`() {
        val m = mic(Source(failStart = MicSourceException("device", null, MicSourceException.Reason.DEVICE_FAILED)))
        try {
            m.start(listener)
        } catch (thrown: MicSourceException) {
            assertEquals(MicSourceException.Reason.DEVICE_FAILED, thrown.reason)
        }
        assertEquals("app: a device failure was treated as a taken microphone", listOf("pause", "source.start", "nudge"), events)
    }

    @Test
    fun `a stop that fails still brings idle listening back`() {
        val m = mic(Source(failStop = IllegalStateException("stop")))
        m.start(listener)
        try {
            m.stop()
        } catch (thrown: IllegalStateException) {
            events += "stop threw"
        }
        assertEquals("app: a failed stop did not nudge", listOf("pause", "source.start", "source.stop", "nudge", "stop threw"), events)
    }

    @Test
    fun `a stop with no start and a second stop do not nudge`() {
        val m = mic()
        m.stop()
        assertEquals("app: a stop with no start nudged", listOf("source.stop"), events)
        events.clear()
        m.start(listener)
        m.stop()
        m.stop()
        assertEquals("app: two stops nudged twice", 1, events.count { it == "nudge" })
    }

    @Test
    fun `a pause that fails keeps the source from starting and leaves no nudge owed`() {
        val m = mic(before = { events += "pause"; throw IllegalStateException("gate") })
        try {
            m.start(listener)
        } catch (thrown: IllegalStateException) {
            events += "start threw"
        }
        m.stop()
        assertEquals("app: a failed pause started the source or nudged", listOf("pause", "start threw", "source.stop"), events)
    }

    @Test
    fun `a capture that ended because the microphone was taken makes idle listening wait and nothing else does`() {
        val m = mic()
        m.onTakeEnded(null)
        m.onTakeEnded(IllegalStateException("x"))
        m.onTakeEnded(MicSourceException("d", null, MicSourceException.Reason.DEVICE_FAILED))
        assertEquals("app: a capture end that was not a taken microphone waited", emptyList<String>(), events)
        m.onTakeEnded(taken())
        assertEquals("app: a taken microphone did not wait", listOf("taken"), events)
    }

    @Test
    fun `the last start failure and the last end failure are kept until the next start`() {
        val startFailure = IllegalStateException("device")
        val source = Source(failStart = startFailure)
        val m = mic(source)
        try {
            m.start(listener)
            throw AssertionError("app: the start failure was swallowed")
        } catch (thrown: IllegalStateException) {
            assertSame("app: another failure was thrown", startFailure, thrown)
        }
        assertSame("app: the last start failure was not kept", startFailure, m.lastStartFailure())
        val endFailure = MicSourceException("device", null, MicSourceException.Reason.DEVICE_FAILED)
        m.onTakeEnded(endFailure)
        assertSame("app: the last end failure was not kept", endFailure, m.lastEndFailure())
        assertSame("app: an end failure did not keep the start failure", startFailure, m.lastStartFailure())
        source.failStart = null
        m.start(listener)
        assertSame("app: a new start kept the last start failure", null, m.lastStartFailure())
        assertSame("app: a new start kept the last end failure", null, m.lastEndFailure())
    }

    private fun guided(source: Source): GuidedRecording {
        var next = 0
        val store = SampleStore(folder.root, IdSource { "s${next++}" }, object : WavEncoder { override fun encode(pcm: FloatArray): ByteArray = ByteArray(1) })
        return GuidedRecording(PhraseRecorder(mic(source)), store)
    }

    @Test
    fun `a guided recording that is cancelled pauses idle first and nudges after`() {
        val g = guided(Source())
        assertEquals(BeginResult.STARTED, g.begin(PhraseKind.WAKE))
        g.cancel()
        assertEquals("app: a cancelled sample did not pause then nudge", listOf("pause", "source.start", "source.stop", "nudge"), events)
    }

    @Test
    fun `a guided recording whose source fails to start still nudges and can begin again`() {
        val source = Source(failStart = IllegalStateException("device"))
        val g = guided(source)
        assertEquals(BeginResult.SOURCE_FAILED, g.begin(PhraseKind.WAKE))
        assertEquals("app: a failed begin did not nudge once", listOf("pause", "source.start", "nudge"), events)
        source.failStart = null
        assertEquals(BeginResult.STARTED, g.begin(PhraseKind.WAKE))
        assertTrue("app: the second begin did not pause idle again", events.count { it == "pause" } == 2)
    }
}
