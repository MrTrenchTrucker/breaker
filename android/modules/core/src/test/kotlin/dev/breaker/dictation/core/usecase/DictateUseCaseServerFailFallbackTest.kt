package dev.breaker.dictation.core.usecase

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AudioFormat
import dev.breaker.dictation.core.model.DictationResult
import dev.breaker.dictation.core.model.DictationSession
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.port.ConnectivityProbe
import dev.breaker.dictation.core.port.Formatter
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.testing.FakeWavEncoder
import dev.breaker.dictation.core.testing.FixedClock
import dev.breaker.dictation.core.testing.InMemorySettingsStore
import dev.breaker.dictation.core.testing.PassThroughFormatter
import dev.breaker.dictation.core.testing.RecordingSttEngine
import dev.breaker.dictation.core.testing.ScriptedConnectivityProbe
import dev.breaker.dictation.core.testing.SequentialIds
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto mode, the server chosen by the probe, and the server attempt then fails: the
 * phone takes over with the same audio, once (issue #721, ADR-053).
 *
 * The phone's text is recorded as LOCAL with `serverPathFailed` set, so the tile shows
 * the orange fallback state; it is formatted on the phone only. When the phone fails
 * too, the driver sees the server's reason. An interrupted take does not fall back.
 * Server mode and local mode are pinned elsewhere (`DictateUseCaseTest`,
 * `NoCloudFallthroughTest`) and are unchanged.
 */
class DictateUseCaseServerFailFallbackTest {
    private val oneSecond = FloatArray(AudioFormat.SAMPLE_RATE_HZ) { 0.1f }

    private fun recording() = DictationSession().arm().startRecording()

    /** A formatter that counts its calls, so a test can prove it was never reached. */
    private class CountingFormatter(private val tag: String) : Formatter {
        var calls = 0
        override fun format(rawText: String): String {
            calls++
            return "$tag($rawText)"
        }
    }

    /** A server engine that throws, and counts the calls it was given. */
    private class CountingThrowingEngine : SttEngine {
        var calls = 0
        override fun transcribe(request: SttRequest): SttResult {
            calls++
            throw IllegalStateException("server engine exploded")
        }
    }

    private fun autoUseCase(
        server: SttEngine,
        local: SttEngine,
        formattingEnabled: Boolean = false,
        serverFormatter: Formatter = PassThroughFormatter,
        localFormatter: Formatter = PassThroughFormatter,
        probe: ConnectivityProbe = ScriptedConnectivityProbe(reachable = true),
        mode: SttMode = SttMode.AUTO,
    ) = DictateUseCase(
        settings = InMemorySettingsStore(AppSettings(mode = mode, formattingEnabled = formattingEnabled)),
        probe = probe,
        localEngine = local,
        serverEngine = server,
        serverFormatter = serverFormatter,
        wavEncoder = FakeWavEncoder,
        clock = FixedClock(),
        ids = SequentialIds(),
        localFormatter = localFormatter,
    )

    @After
    fun clearInterruptFlag() {
        // The interrupt test leaves the flag set on purpose; clear it so no later
        // test on this thread inherits it.
        Thread.interrupted()
    }

    private fun assertPhoneTookOver(serverFailure: RecordingSttEngine, why: String) {
        val local = RecordingSttEngine.succeeding("phone words")
        val result = autoUseCase(server = serverFailure, local = local).dictate(recording(), oneSecond)

        assertTrue("core: $why must fall back to the phone, got $result", result is DictationResult.Success)
        val t = (result as DictationResult.Success).transcription
        assertEquals("core: the fallback text is the phone's", "phone words", t.text)
        assertEquals("core: the fallback is recorded as a phone transcript", TranscriptionSource.LOCAL, t.source)
        assertTrue("core: the fallback must set serverPathFailed so the tile shows orange", t.serverPathFailed)
        assertEquals("core: the server is tried once, never retried", 1, serverFailure.callCount)
        assertEquals("core: the phone is tried once", 1, local.callCount)
        assertArrayEquals(
            "core: the phone gets the same audio the server got",
            serverFailure.requests.single().pcm,
            local.requests.single().pcm,
            0f,
        )
        assertEquals("core: a fallback success leaves the session sending", DictationState.SENDING, result.session.state)
    }

    @Test
    fun `an unreachable server after a good probe falls back to the phone`() {
        assertPhoneTookOver(RecordingSttEngine.failing(SttError.SERVER_UNREACHABLE, "no answer"), "an unreachable server")
    }

    @Test
    fun `a server timeout falls back to the phone`() {
        assertPhoneTookOver(RecordingSttEngine.failing(SttError.TIMEOUT, "no answer in time"), "a server timeout")
    }

    @Test
    fun `a missing server key falls back to the phone`() {
        assertPhoneTookOver(RecordingSttEngine.failing(SttError.OTHER, "The server key is not set."), "a missing key")
    }

    @Test
    fun `a server engine that throws falls back to the phone`() {
        val server = CountingThrowingEngine()
        val local = RecordingSttEngine.succeeding("phone words")

        val result = autoUseCase(server = server, local = local).dictate(recording(), oneSecond)

        assertTrue("core: a throwing server engine must fall back to the phone, got $result", result is DictationResult.Success)
        val t = (result as DictationResult.Success).transcription
        assertEquals("core: the fallback is recorded as a phone transcript", TranscriptionSource.LOCAL, t.source)
        assertTrue("core: the fallback must set serverPathFailed", t.serverPathFailed)
        assertEquals("core: the server is tried once", 1, server.calls)
        assertEquals("core: the phone is tried once", 1, local.callCount)
    }

    @Test
    fun `when the phone fails too the driver sees the server's reason`() {
        val server = RecordingSttEngine.failing(SttError.OTHER, "The server key is not set.")
        val local = RecordingSttEngine.failing(SttError.LOCAL_MODEL_MISSING, "no model")

        val result = autoUseCase(server = server, local = local).dictate(recording(), oneSecond)

        assertTrue("core: both failing must be a failure, got $result", result is DictationResult.Failure)
        val failure = result as DictationResult.Failure
        assertEquals("core: the server's error wins when both fail", SttError.OTHER, failure.error)
        assertEquals("core: the server's sentence wins when both fail", "The server key is not set.", failure.detail)
        assertEquals("core: the session carries the server's error", SttError.OTHER, failure.session.lastError)
        assertEquals("core: a failed take leaves the session in ERROR", DictationState.ERROR, failure.session.state)
        assertEquals("core: the server is tried once", 1, server.callCount)
        assertEquals("core: the phone is tried once", 1, local.callCount)
    }

    @Test
    fun `an interrupted server attempt does not fall back and keeps the flag`() {
        val server = RecordingSttEngine("interrupted") {
            // As the real server engine does: re-arm the flag and answer a failure.
            Thread.currentThread().interrupt()
            SttResult.failure(SttError.OTHER, "interrupted")
        }
        val local = RecordingSttEngine.succeeding("phone words")

        val result = autoUseCase(server = server, local = local).dictate(recording(), oneSecond)

        assertTrue("core: an interrupted take must stay a failure, got $result", result is DictationResult.Failure)
        assertEquals("core: an interrupted take must not try the phone", 0, local.callCount)
        assertTrue("core: the interrupt flag must still be set for the caller", Thread.currentThread().isInterrupted)
    }

    @Test
    fun `the fallback text is formatted on the phone, never by the server formatter`() {
        val serverFormatter = CountingFormatter("cloud")
        val localFormatter = CountingFormatter("phone")
        val useCase = autoUseCase(
            server = RecordingSttEngine.failing(SttError.SERVER_UNREACHABLE),
            local = RecordingSttEngine.succeeding("words"),
            formattingEnabled = true,
            serverFormatter = serverFormatter,
            localFormatter = localFormatter,
        )

        val outcome = useCase.dictate(recording(), oneSecond)
        assertTrue("core: a failed server attempt with formatting on must fall back, got $outcome", outcome is DictationResult.Success)
        val result = outcome as DictationResult.Success

        assertEquals("core: the server formatter must never see a phone transcript", 0, serverFormatter.calls)
        assertEquals("core: the phone formatter formats the fallback", 1, localFormatter.calls)
        assertEquals("phone(words)", result.transcription.text)
    }

    @Test
    fun `a server success in auto never touches the phone`() {
        val server = RecordingSttEngine.succeeding("server words")
        val local = RecordingSttEngine.succeeding("phone words")

        val outcome = autoUseCase(server = server, local = local).dictate(recording(), oneSecond)
        assertTrue("core: a server success in auto must succeed, got $outcome", outcome is DictationResult.Success)
        val result = outcome as DictationResult.Success

        assertEquals("core: a server success must not try the phone", 0, local.callCount)
        assertEquals(TranscriptionSource.SERVER, result.transcription.source)
        assertFalse("core: a server success must not set serverPathFailed", result.transcription.serverPathFailed)
    }

    @Test
    fun `a failed auto server attempt invalidates the probe exactly once`() {
        val probe = ScriptedConnectivityProbe(reachable = true)
        val server = RecordingSttEngine.failing(SttError.SERVER_UNREACHABLE, "no answer")
        val local = RecordingSttEngine.succeeding("phone words")
        val result = autoUseCase(server = server, local = local, probe = probe).dictate(recording(), oneSecond)

        assertTrue("core: must fall back to the phone, got $result", result is DictationResult.Success)
        assertEquals("core: probe invalidate called exactly once after failed Auto attempt", 1, probe.invalidateCount)
        assertEquals("core: server tried once", 1, server.callCount)
    }

    @Test
    fun `a server success in auto does not invalidate the probe`() {
        val probe = ScriptedConnectivityProbe(reachable = true)
        val server = RecordingSttEngine.succeeding("server words")
        val local = RecordingSttEngine.succeeding("phone words")
        val result = autoUseCase(server = server, local = local, probe = probe).dictate(recording(), oneSecond)

        assertTrue("core: server success must succeed, got $result", result is DictationResult.Success)
        assertEquals("core: probe invalidate never called on server success", 0, probe.invalidateCount)
    }

    @Test
    fun `a failed server attempt in server mode does not invalidate the probe`() {
        val probe = ScriptedConnectivityProbe(reachable = true)
        val server = RecordingSttEngine.failing(SttError.SERVER_UNREACHABLE, "no answer")
        val local = RecordingSttEngine.succeeding("phone words")
        val result = autoUseCase(server = server, local = local, probe = probe, mode = SttMode.SERVER).dictate(recording(), oneSecond)

        assertTrue("core: server mode failure must stay a failure, got $result", result is DictationResult.Failure)
        assertEquals("core: probe invalidate never called in server mode", 0, probe.invalidateCount)
    }

    @Test
    fun `an interrupted server attempt does not invalidate the probe`() {
        val probe = ScriptedConnectivityProbe(reachable = true)
        val server = RecordingSttEngine("interrupted") {
            Thread.currentThread().interrupt()
            SttResult.failure(SttError.OTHER, "interrupted")
        }
        val local = RecordingSttEngine.succeeding("phone words")
        val result = autoUseCase(server = server, local = local, probe = probe).dictate(recording(), oneSecond)

        assertTrue("core: interrupted take must stay a failure, got $result", result is DictationResult.Failure)
        assertEquals("core: probe invalidate never called on interrupted take", 0, probe.invalidateCount)
    }

    @Test
    fun `a probe whose invalidate throws does not change the take`() {
        val probe = object : ConnectivityProbe {
            override fun isServerReachable(): Boolean = true
            override fun invalidate() { throw RuntimeException("probe explode") }
        }
        val server = RecordingSttEngine.failing(SttError.SERVER_UNREACHABLE, "no answer")
        val local = RecordingSttEngine.succeeding("phone words")
        val result = autoUseCase(server = server, local = local, probe = probe).dictate(recording(), oneSecond)

        assertTrue("core: throwing invalidate must not break the fallback, got $result", result is DictationResult.Success)
        assertEquals("core: fallback text is the phone's", "phone words", (result as DictationResult.Success).transcription.text)
    }
}
