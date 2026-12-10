package dev.breaker.dictation.core.usecase

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.AudioFormat
import dev.breaker.dictation.core.model.DictationResult
import dev.breaker.dictation.core.model.DictationSession
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.testing.FakeWavEncoder
import dev.breaker.dictation.core.testing.FixedClock
import dev.breaker.dictation.core.testing.InMemorySettingsStore
import dev.breaker.dictation.core.testing.PassThroughFormatter
import dev.breaker.dictation.core.testing.ScriptedConnectivityProbe
import dev.breaker.dictation.core.testing.SequentialIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cap on the phone attempt after a server failure in AUTO (remainingPhoneMs). A null value is no cap;
 * zero or less refuses the phone attempt and returns the server's failure; the provider is read only on the
 * AUTO fallback branch, never for a LOCAL or SERVER take and never after a server success.
 */
class DictateUseCasePhoneCapTest {
    private val oneSecond = FloatArray(AudioFormat.SAMPLE_RATE_HZ) { 0.1f }

    private fun recording() = DictationSession().arm().startRecording()

    /** An engine that returns one fixed result and counts its calls. */
    private class CountingEngine(private val result: SttResult) : SttEngine {
        var calls = 0
        override fun transcribe(request: SttRequest): SttResult {
            calls++
            return result
        }
    }

    /** A provider that returns one fixed value and counts its reads. */
    private class CountingProvider(private val value: Long?) : () -> Long? {
        var reads = 0
        override fun invoke(): Long? {
            reads++
            return value
        }
    }

    private val serverFailure = SttResult.Failure(dev.breaker.dictation.core.model.SttError.OTHER, "server down (test)")

    private fun useCase(
        mode: SttMode,
        server: SttEngine,
        phone: SttEngine,
        cap: CountingProvider,
    ) = DictateUseCase(
        settings = InMemorySettingsStore(AppSettings(mode = mode)),
        probe = ScriptedConnectivityProbe(reachable = true),
        localEngine = phone,
        serverEngine = server,
        serverFormatter = PassThroughFormatter,
        wavEncoder = FakeWavEncoder,
        clock = FixedClock(),
        ids = SequentialIds(),
        localFormatter = PassThroughFormatter,
        remainingPhoneMs = cap,
    )

    @Test
    fun `zero left refuses the phone attempt and returns the server's failure`() {
        val server = CountingEngine(serverFailure)
        val phone = CountingEngine(SttResult.Success("phone text"))
        val cap = CountingProvider(0L)
        val result = useCase(SttMode.AUTO, server, phone, cap).dictate(recording(), oneSecond)
        assertEquals("the phone engine must never be called with no time left", 0, phone.calls)
        assertTrue("the result is the server's failure", result is DictationResult.Failure)
        assertEquals("server down (test)", (result as DictationResult.Failure).detail)
    }

    @Test
    fun `a negative left refuses the phone attempt too`() {
        val server = CountingEngine(serverFailure)
        val phone = CountingEngine(SttResult.Success("phone text"))
        val result = useCase(SttMode.AUTO, server, phone, CountingProvider(-1L)).dictate(recording(), oneSecond)
        assertEquals("a negative remaining time refuses the phone attempt", 0, phone.calls)
        assertTrue("the server's failure is returned", result is DictationResult.Failure)
    }

    @Test
    fun `one millisecond left lets the phone attempt run`() {
        val server = CountingEngine(serverFailure)
        val phone = CountingEngine(SttResult.Success("phone text"))
        val result = useCase(SttMode.AUTO, server, phone, CountingProvider(1L)).dictate(recording(), oneSecond)
        assertEquals("with time left the phone is called once", 1, phone.calls)
        assertTrue("the phone success is returned", result is DictationResult.Success)
        assertEquals(TranscriptionSource.LOCAL, (result as DictationResult.Success).transcription.source)
    }

    @Test
    fun `a null cap is no cap and the phone attempt runs`() {
        val server = CountingEngine(serverFailure)
        val phone = CountingEngine(SttResult.Success("phone text"))
        val result = useCase(SttMode.AUTO, server, phone, CountingProvider(null)).dictate(recording(), oneSecond)
        assertEquals("no cap means the phone attempt is made", 1, phone.calls)
        assertTrue(result is DictationResult.Success)
    }

    @Test
    fun `a local take never reads the cap`() {
        val phone = CountingEngine(SttResult.Success("phone text"))
        val server = CountingEngine(serverFailure)
        val cap = CountingProvider(0L)
        val result = useCase(SttMode.LOCAL, server, phone, cap).dictate(recording(), oneSecond)
        assertEquals("the provider is never read for a local take", 0, cap.reads)
        assertEquals("the local engine runs", 1, phone.calls)
        assertTrue(result is DictationResult.Success)
    }

    @Test
    fun `a server take never reads the cap and never falls back`() {
        val phone = CountingEngine(SttResult.Success("phone text"))
        val server = CountingEngine(serverFailure)
        val cap = CountingProvider(60_000L)
        useCase(SttMode.SERVER, server, phone, cap).dictate(recording(), oneSecond)
        assertEquals("the provider is never read for a server take", 0, cap.reads)
        assertEquals("a server take never reaches the phone", 0, phone.calls)
    }

    @Test
    fun `a server success never reads the cap`() {
        val server = CountingEngine(SttResult.Success("from the server"))
        val phone = CountingEngine(SttResult.Success("phone text"))
        val cap = CountingProvider(0L)
        val result = useCase(SttMode.AUTO, server, phone, cap).dictate(recording(), oneSecond)
        assertEquals("the provider is never read when the server succeeds", 0, cap.reads)
        assertEquals("no phone attempt after a server success", 0, phone.calls)
        assertTrue(result is DictationResult.Success)
    }

    @Test
    fun `the nine-parameter constructor keeps the auto fallback unchanged`() {
        val server = CountingEngine(serverFailure)
        val phone = CountingEngine(SttResult.Success("phone text"))
        val useCase = DictateUseCase(
            settings = InMemorySettingsStore(AppSettings(mode = SttMode.AUTO)),
            probe = ScriptedConnectivityProbe(reachable = true),
            localEngine = phone,
            serverEngine = server,
            serverFormatter = PassThroughFormatter,
            wavEncoder = FakeWavEncoder,
            clock = FixedClock(),
            ids = SequentialIds(),
            localFormatter = PassThroughFormatter,
        )
        val result = useCase.dictate(recording(), oneSecond)
        assertEquals("with no cap the nine-parameter caller falls back to the phone once", 1, phone.calls)
        assertTrue(result is DictationResult.Success)
    }

    @Test
    fun `there is a ten-parameter primary and a nine-parameter secondary, and neither has a default`() {
        val constructors = DictateUseCase::class.java.declaredConstructors
        val sizes = constructors.map { it.parameterTypes.size }
        assertTrue("expected a ten-parameter constructor, found $sizes", sizes.contains(10))
        assertTrue("expected a nine-parameter constructor, found $sizes", sizes.contains(9))
        for (constructor in constructors) {
            assertFalse(
                "no constructor may carry a default marker",
                constructor.parameterTypes.any { it.name == "kotlin.jvm.internal.DefaultConstructorMarker" },
            )
        }
    }
}
