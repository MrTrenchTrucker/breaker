package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.usecase.DictateUseCase
import dev.breaker.dictation.core.usecase.SendUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What is recorded in Local mode stays on the phone. The rule of the gate reads the mode when a take fails, and the
 * user can switch to Server mode while the phone is at work, so the slot notes the mode of the take itself.
 */
internal class LocalTakeNeverOfferedTest {
    private val settings = FakeSettingsStore(AppSettings(mode = SttMode.LOCAL))
    private val server = FakeSttEngine(SttResult.failure(SttError.SERVER_UNREACHABLE, "The server did not answer."))
    private val audio = FakeAudioSource()
    private var whileThePhoneWorks: () -> Unit = {}
    private val phone = object : SttEngine {
        override fun transcribe(request: SttRequest): SttResult {
            whileThePhoneWorks()
            return SttResult.failure(SttError.OTHER, STAND_IN_LOCAL_DETAIL)
        }
    }
    private val gate = RecordReady(
        model = FakeModelReady(false),
        mode = { settings.load().mode },
        serverAddressSet = { true },
        serverAnsweredUp = { true },
        signedIn = { true },
    )
    private val runner: DictationRunner by lazy {
        val kept = KeptTake({ 1_000L }, { settings.load().mode })
        val dictate = DictateUseCase(
            settings = settings,
            probe = FakeProbe(reachable = true),
            localEngine = phone,
            serverEngine = server,
            serverFormatter = CountingFormatter(),
            wavEncoder = FixedWavEncoder(),
            clock = fixedClock,
            ids = SequenceIds(),
            localFormatter = CountingFormatter(),
        )
        dictate.onFailedAudio = { samples -> if (gate.keepsFailedServerTake()) kept.keep(samples) }
        DictationRunner(dictate, SendUseCase(FakeCommitter(), RecordingHistoryStore()), audio, serverLinkArmed(), null).also { it.kept = kept }
    }

    private fun switchTo(mode: SttMode) {
        settings.current = AppSettings(mode = mode)
    }

    private fun begin() {
        assertEquals("app: the take did not start", BeginResult.Recording, runner.begin())
        audio.deliver(speech())
    }

    private fun end(): TakeEnd.Failure = TakeFinisher(TakePortAdapter(runner)).finishTake() as TakeEnd.Failure

    private fun assertNeverOffered(asked: Int) {
        assertEquals("app: a Local take must not be kept", KeptState.NONE, runner.keptState())
        assertTrue("app: a Local take cannot be sent again", runner.retryKept() is FinishResult.Failed)
        assertEquals("app: the server must not get the Local take by a retry", asked, server.calls)
    }

    @Test
    fun `a local take that fails after a switch to server mode is never offered`() {
        whileThePhoneWorks = { switchTo(SttMode.SERVER) }
        begin()
        assertEquals("app: the phone's reason must be shown, not an offer", STAND_IN_LOCAL_DETAIL, end().sentence)
        assertNeverOffered(asked = 0)
    }

    @Test
    fun `a local take is not offered in auto mode either`() {
        whileThePhoneWorks = { switchTo(SttMode.AUTO) }
        begin()
        end()
        assertNeverOffered(asked = 0)
    }

    @Test
    fun `a take that begins in local mode is not kept although server mode is on when it ends`() {
        begin()
        switchTo(SttMode.SERVER)
        end()
        assertNeverOffered(asked = 1)
    }

    @Test
    fun `a take that ends in local mode is not kept although it began in server mode`() {
        switchTo(SttMode.SERVER)
        begin()
        switchTo(SttMode.LOCAL)
        whileThePhoneWorks = { switchTo(SttMode.SERVER) }
        end()
        assertNeverOffered(asked = 0)
    }

    @Test
    fun `the next take of server mode is kept again`() {
        whileThePhoneWorks = { switchTo(SttMode.SERVER) }
        begin()
        end()
        begin()
        assertEquals("app: the tile must offer a take of Server mode", KeptSentences.KEPT, end().sentence)
        assertEquals(KeptState.KEPT, runner.keptState())
    }
}
