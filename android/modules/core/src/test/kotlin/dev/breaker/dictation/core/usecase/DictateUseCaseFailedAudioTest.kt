package dev.breaker.dictation.core.usecase

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AudioFormat
import dev.breaker.dictation.core.model.DictationResult
import dev.breaker.dictation.core.model.DictationSession
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.testing.FakeWavEncoder
import dev.breaker.dictation.core.testing.FixedClock
import dev.breaker.dictation.core.testing.InMemorySettingsStore
import dev.breaker.dictation.core.testing.PassThroughFormatter
import dev.breaker.dictation.core.testing.RecordingSttEngine
import dev.breaker.dictation.core.testing.ScriptedConnectivityProbe
import dev.breaker.dictation.core.testing.SequentialIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A take whose transcription failed offers its audio to an optional hook, so a caller can keep it for a
 * retry. The hook gets the same array the attempt used; unset it changes nothing; a hook that throws never
 * costs the take its failure answer; a take that succeeds offers nothing.
 */
class DictateUseCaseFailedAudioTest {
    private val oneSecond = FloatArray(AudioFormat.SAMPLE_RATE_HZ) { 0.1f }

    private fun recording() = DictationSession().arm().startRecording()

    private fun useCase(server: RecordingSttEngine, local: RecordingSttEngine) = DictateUseCase(
        settings = InMemorySettingsStore(AppSettings(mode = SttMode.AUTO)),
        probe = ScriptedConnectivityProbe(reachable = true),
        localEngine = local,
        serverEngine = server,
        serverFormatter = PassThroughFormatter,
        wavEncoder = FakeWavEncoder,
        clock = FixedClock(),
        ids = SequentialIds(),
        localFormatter = PassThroughFormatter,
    )

    private fun failingServer() = RecordingSttEngine.failing(SttError.SERVER_UNREACHABLE, "no answer")

    private fun noModel() = RecordingSttEngine.failing(SttError.LOCAL_MODEL_MISSING, "no model")

    @Test
    fun `the failure hook gets the audio of a failed take`() {
        val uc = useCase(failingServer(), noModel())
        val offered = ArrayList<FloatArray>()
        uc.onFailedAudio = { offered.add(it) }
        val result = uc.dictate(recording(), oneSecond)
        assertTrue("core: the take must fail, got $result", result is DictationResult.Failure)
        assertEquals("core: the hook is called once", 1, offered.size)
        assertSame("core: the hook gets the same array, not a copy", oneSecond, offered.single())
    }

    @Test
    fun `no hook set changes nothing`() {
        val uc = useCase(failingServer(), noModel())
        val result = uc.dictate(recording(), oneSecond)
        assertTrue("core: a failed take without a hook fails as before, got $result", result is DictationResult.Failure)
        assertEquals("core: the server's reason is still the answer", SttError.SERVER_UNREACHABLE, (result as DictationResult.Failure).error)
    }

    @Test
    fun `a hook that throws still returns the failure`() {
        val uc = useCase(failingServer(), noModel())
        uc.onFailedAudio = { throw IllegalStateException("cannot keep") }
        val result = uc.dictate(recording(), oneSecond)
        assertTrue("core: a hook that throws must not change the answer, got $result", result is DictationResult.Failure)
        assertEquals("core: the failure keeps the server's reason", SttError.SERVER_UNREACHABLE, (result as DictationResult.Failure).error)
    }

    @Test
    fun `a take that succeeds offers nothing`() {
        val uc = useCase(RecordingSttEngine.succeeding("words"), noModel())
        val offered = ArrayList<FloatArray>()
        uc.onFailedAudio = { offered.add(it) }
        val result = uc.dictate(recording(), oneSecond)
        assertTrue("core: the take must succeed, got $result", result is DictationResult.Success)
        assertTrue("core: a good take offers no audio", offered.isEmpty())
    }
}
