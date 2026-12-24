package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.usecase.DictateUseCase
import dev.breaker.dictation.core.usecase.SendUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one rule that says whether a failed take is kept, and the bounds of a take that Server mode keeps although the
 * phone has a model: five minutes, 120 seconds of audio, and gone when the mode changes.
 */
internal class FailedServerTakeRuleTest {
    private val settings = FakeSettingsStore(AppSettings(mode = SttMode.SERVER))
    private val model = FakeModelReady(true)
    private var modeThrows = false
    private val gate = RecordReady(
        model = model,
        mode = { if (modeThrows) throw IllegalStateException("settings") else settings.load().mode },
        serverAddressSet = { true },
        serverAnsweredUp = { true },
        signedIn = { true },
    )

    private var now: Long = 1_000L
    private var failedAudio: FloatArray = FloatArray(0)
    private val server = FakeSttEngine(SttResult.failure(SttError.SERVER_UNREACHABLE, "The server did not answer."))
    private val audio = FakeAudioSource()
    private val runner: DictationRunner by lazy {
        val kept = KeptTake({ now }, { settings.load().mode })
        val dictate = DictateUseCase(
            settings = settings,
            probe = FakeProbe(reachable = true),
            localEngine = FakeSttEngine(SttResult.Success("phone text")),
            serverEngine = server,
            serverFormatter = CountingFormatter(),
            wavEncoder = FixedWavEncoder(),
            clock = fixedClock,
            ids = SequenceIds(),
            localFormatter = CountingFormatter(),
        )
        dictate.onFailedAudio = { samples -> failedAudio = samples; if (gate.keepsFailedServerTake()) kept.keep(samples) }
        DictationRunner(dictate, SendUseCase(FakeCommitter(), RecordingHistoryStore()), audio, serverLinkArmed(), null).also { it.kept = kept }
    }

    private fun keeps(mode: SttMode, hasModel: Boolean): Boolean {
        settings.current = AppSettings(mode = mode)
        model.ready = hasModel
        return gate.keepsFailedServerTake()
    }

    /** Takes [samples] in Server mode with a phone model; the server fails. Answers how the tile's finish ended. */
    private fun failedTake(samples: FloatArray): TakeEnd {
        assertEquals("app: the take did not start", BeginResult.Recording, runner.begin())
        audio.deliver(samples)
        return TakeFinisher(TakePortAdapter(runner)).finishTake()
    }

    private fun assertWiped() = assertTrue("app: the audio must be overwritten with zeros", failedAudio.isNotEmpty() && failedAudio.all { it == 0.0f })

    @Test
    fun `server mode always keeps, auto only with no phone model, local never`() {
        assertTrue("app: Server mode with a phone model must keep", keeps(SttMode.SERVER, hasModel = true))
        assertTrue("app: Server mode with no phone model must keep", keeps(SttMode.SERVER, hasModel = false))
        assertFalse("app: Auto with a phone model must not keep", keeps(SttMode.AUTO, hasModel = true))
        assertTrue("app: Auto with no phone model must keep", keeps(SttMode.AUTO, hasModel = false))
        assertFalse("app: Local with a phone model must not keep", keeps(SttMode.LOCAL, hasModel = true))
        assertFalse("app: Local with no phone model must not keep", keeps(SttMode.LOCAL, hasModel = false))
    }

    @Test
    fun `a mode that cannot be read keeps nothing, and a model that cannot be read counts as none`() {
        model.error = IllegalStateException("store")
        assertTrue("app: Server mode does not hang on the model", keeps(SttMode.SERVER, hasModel = true))
        assertTrue("app: Auto with an unreadable model must keep", keeps(SttMode.AUTO, hasModel = true))
        modeThrows = true
        assertFalse("app: an unreadable mode must take the Local rule", gate.keepsFailedServerTake())
    }

    @Test
    fun `a take that server mode keeps is wiped after five minutes`() {
        val end = failedTake(speech())
        assertEquals("app: the tile must offer the recording again", KeptSentences.KEPT, (end as TakeEnd.Failure).sentence)
        now += KeptTake.MAX_AGE_MS
        assertEquals("app: at five minutes it must be kept", KeptState.KEPT, runner.keptState())
        now += 1L
        assertEquals("app: after five minutes it must be gone", KeptState.NONE, runner.keptState())
        assertWiped()
        assertTrue("app: a wiped take cannot be sent", runner.retryKept() is FinishResult.Failed)
        assertEquals("app: the server must not be asked again", 1, server.calls)
    }

    @Test
    fun `a take of more than 120 seconds is not kept in server mode`() {
        val end = failedTake(FloatArray(KeptTake.MAX_SAMPLES + 1) { 0.2f })
        assertEquals("app: the tile must name the length", KeptSentences.TOO_LONG, (end as TakeEnd.Failure).sentence)
        assertEquals(KeptState.TOO_LONG, runner.keptState())
        assertTrue("app: it cannot be sent again", runner.retryKept() is FinishResult.Failed)
    }

    @Test
    fun `leaving server mode wipes the take it kept`() {
        failedTake(speech())
        settings.current = AppSettings(mode = SttMode.AUTO)
        assertEquals("app: a changed mode must drop the kept take", KeptState.NONE, runner.keptState())
        assertWiped()
    }
}
