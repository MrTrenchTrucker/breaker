package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.usecase.DictateUseCase
import dev.breaker.dictation.core.usecase.SendUseCase
import dev.breaker.dictation.service.DictationServiceController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the keep and the retry through the real runner and use case: a take that fails with no phone model is
 * kept in memory; one retry sends the same bytes through the same path; a success, a newer take, a cancel,
 * a sign-out, a mode change and the age each end it; a refused or failed retry keeps it.
 */
internal class KeptTakeRunnerTest {

    /** A server engine that notes the audio of each call (a copy, taken at the call) and answers [result]. */
    private class NotingEngine(var result: SttResult) : SttEngine {
        val heard: MutableList<FloatArray> = ArrayList()
        override fun transcribe(request: SttRequest): SttResult {
            heard.add(request.pcm.copyOf())
            return result
        }
    }

    private val serverDown: SttResult = SttResult.failure(SttError.SERVER_UNREACHABLE, "The server did not answer.")
    private val server = NotingEngine(serverDown)
    private val settings = FakeSettingsStore(AppSettings(mode = SttMode.AUTO))
    private val audio = FakeAudioSource()
    private val controller = DictationServiceController(SwitchPermission(true), RecordingLauncher())
    private var now: Long = 1_000L
    private var keepHook: Boolean = true
    private var offered: FloatArray? = null
    private val kept = KeptTake({ now }, { settings.load().mode })
    private val runner: DictationRunner

    init {
        val dictate = DictateUseCase(
            settings = settings,
            probe = FakeProbe(reachable = true),
            localEngine = FakeSttEngine(SttResult.failure(SttError.LOCAL_MODEL_MISSING, "No model installed.")),
            serverEngine = server,
            serverFormatter = CountingFormatter(),
            wavEncoder = FixedWavEncoder(),
            clock = fixedClock,
            ids = SequenceIds(),
            localFormatter = CountingFormatter(),
        )
        dictate.onFailedAudio = { a -> offered = a; if (keepHook) kept.keep(a) }
        runner = DictationRunner(dictate, SendUseCase(FakeCommitter(), RecordingHistoryStore()), audio, controller, null)
        runner.kept = kept
        controller.adopt()
    }

    private fun failedTake(samples: FloatArray = speech()): FinishResult {
        runner.begin()
        audio.deliver(samples)
        return runner.finish()
    }

    private fun spoken(a: FloatArray): Boolean = a.isNotEmpty() && a.all { it == 0.2f }

    @Test
    fun `a failed no-model take is kept`() {
        val result = failedTake()
        assertTrue("app: the take must fail", result is FinishResult.Failed)
        assertEquals("app: the failed take must be kept", KeptState.KEPT, runner.keptState())
        assertTrue("app: the kept audio is what was spoken", spoken(offered!!))
    }

    @Test
    fun `a failed take is not kept when the keep condition is off`() {
        keepHook = false
        failedTake()
        assertEquals("app: a take with a phone model is not kept", KeptState.NONE, runner.keptState())
    }

    @Test
    fun `a retry sends the same bytes`() {
        failedTake()
        server.result = SttResult.Success("hello again")
        val retried = runner.retryKept()
        assertTrue("app: the retry must produce text", retried is FinishResult.ReadyToSend)
        assertEquals("app: the server heard the audio twice", 2, server.heard.size)
        assertTrue("app: the retry must send the same bytes as the first attempt", server.heard[0].contentEquals(server.heard[1]))
        assertTrue("app: the bytes are the spoken audio", spoken(server.heard[1]))
    }

    @Test
    fun `a successful retry clears the slot and overwrites the audio`() {
        failedTake()
        val original = offered!!
        server.result = SttResult.Success("hello again")
        runner.retryKept()
        assertEquals("app: a successful retry clears the slot", KeptState.NONE, runner.keptState())
        assertTrue("app: the audio must be overwritten with zeros once the retry is over", original.all { it == 0.0f })
        assertEquals("app: the retry leaves the runner ready to send", DictationState.SENDING, runner.sessionState)
    }

    @Test
    fun `a failed retry keeps the same audio`() {
        failedTake()
        val original = offered!!
        val retried = runner.retryKept()
        assertTrue("app: a second failure is a failure", retried is FinishResult.Failed)
        assertEquals("app: the audio stays kept", KeptState.KEPT, runner.keptState())
        assertTrue("app: the same array is kept, not zeroed", spoken(original))
        assertEquals("app: the runner is idle again", DictationState.IDLE, runner.sessionState)
    }

    @Test
    fun `a newer begin clears the slot`() {
        failedTake()
        val original = offered!!
        runner.begin()
        assertEquals("app: a new recording clears the kept take", KeptState.NONE, runner.keptState())
        assertTrue("app: the old audio is overwritten", original.all { it == 0.0f })
    }

    @Test
    fun `a second failed take replaces the first`() {
        failedTake()
        val first = offered!!
        failedTake(FloatArray(1_600) { 0.2f })
        assertEquals("app: the newer failed take is kept", KeptState.KEPT, runner.keptState())
        assertTrue("app: the first audio is overwritten", first.all { it == 0.0f })
        assertEquals("app: the kept audio is the newer one", 1_600, offered!!.size)
    }

    @Test
    fun `a cancel clears the slot`() {
        failedTake()
        runner.cancel()
        assertEquals("app: a cancel, a switch-off or a service end drops the kept take", KeptState.NONE, runner.keptState())
    }

    @Test
    fun `a sign-out clears the slot`() {
        failedTake()
        runner.clearKept()
        assertEquals("app: a sign-out drops the kept take", KeptState.NONE, runner.keptState())
    }

    @Test
    fun `a mode change clears the slot`() {
        failedTake()
        settings.current = AppSettings(mode = SttMode.LOCAL)
        assertEquals("app: a changed mode drops the kept take", KeptState.NONE, runner.keptState())
    }

    @Test
    fun `a take older than five minutes is not retried`() {
        failedTake()
        now += KeptTake.MAX_AGE_MS + 1L
        val retried = runner.retryKept()
        assertTrue("app: an expired take cannot be retried", retried is FinishResult.Failed)
        assertEquals("app: the server was not asked again", 1, server.heard.size)
    }

    @Test
    fun `a take longer than the limit is not kept and reads as too long`() {
        failedTake(FloatArray(KeptTake.MAX_SAMPLES + 1) { 0.2f })
        assertEquals("app: an over-long take is not kept", KeptState.TOO_LONG, runner.keptState())
        assertTrue("app: it cannot be retried", runner.retryKept() is FinishResult.Failed)
    }

    @Test
    fun `a retry with nothing kept fails without asking the server`() {
        val retried = runner.retryKept()
        assertTrue("app: nothing kept, nothing sent", retried is FinishResult.Failed)
        assertEquals("app: the server was not asked", 0, server.heard.size)
    }
}
