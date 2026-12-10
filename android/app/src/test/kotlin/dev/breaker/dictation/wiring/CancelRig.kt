package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.usecase.DictateUseCase
import dev.breaker.dictation.core.usecase.SendUseCase
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.stt.ondevice.ModelLoader
import dev.breaker.dictation.stt.ondevice.ModelLoaderPort
import dev.breaker.dictation.stt.ondevice.OnDeviceSttEngine
import dev.breaker.dictation.stt.ondevice.SherpaModel
import dev.breaker.dictation.stt.ondevice.SherpaRecognizer
import dev.breaker.dictation.stt.ondevice.SherpaTranscript
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Every wait in the cancel tests is bounded by this many seconds; a wait that runs out fails by name. */
internal const val CANCEL_RIG_BOUND_SECONDS: Long = 5L

/** A phone recognizer: its decode announces itself on [entered] and then waits, bounded, on [release]. */
internal class GatedRecognizer : SherpaRecognizer {
    val entered: CountDownLatch = CountDownLatch(1)
    val release: CountDownLatch = CountDownLatch(1)

    @Volatile
    var decodes: Int = 0
        private set

    @Volatile
    var releases: Int = 0
        private set

    override fun decode(pcm: FloatArray, sampleRateHz: Int): SherpaTranscript {
        decodes += 1
        entered.countDown()
        release.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS)
        return SherpaTranscript("phone text", emptyList(), "en")
    }

    override fun release() {
        releases += 1
    }
}

/** A model loader that counts its calls and hands out one recognizer. */
internal class CountingLoader(private val recognizer: SherpaRecognizer) : ModelLoaderPort {
    @Volatile
    var loads: Int = 0
        private set

    override fun load(modelId: String): ModelLoader.LoadResult {
        loads += 1
        return ModelLoader.LoadResult.Ready(SherpaModel(modelId, File("cancel-rig-model"), "cancel-rig-digest"), recognizer)
    }
}

/** A server that answers a failure at once and counts its calls. */
internal class FailingServer : SttEngine {
    @Volatile
    var calls: Int = 0
        private set

    override fun transcribe(request: SttRequest): SttResult {
        calls += 1
        return SttResult.failure(SttError.OTHER, "server down (test)")
    }
}

/**
 * A server that blocks interruptibly, the way the real server engine does: an interrupt ends the wait
 * with a failure and re-arms the thread's flag. A wait that runs out answers a failure after the bound.
 */
internal class InterruptibleServer : SttEngine {
    val entered: CountDownLatch = CountDownLatch(1)

    /** Counted down when an interrupt has ended the wait. */
    val interrupted: CountDownLatch = CountDownLatch(1)

    /** Never counted down by the test: the wait ends by the interrupt or by the bound. */
    private val gate: CountDownLatch = CountDownLatch(1)

    @Volatile
    var calls: Int = 0
        private set

    @Volatile
    var interruptSeen: Boolean = false
        private set

    override fun transcribe(request: SttRequest): SttResult {
        calls += 1
        entered.countDown()
        return try {
            gate.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS)
            SttResult.failure(SttError.OTHER, "server wait ran out (test)")
        } catch (e: InterruptedException) {
            interruptSeen = true
            interrupted.countDown()
            Thread.currentThread().interrupt()
            SttResult.failure(SttError.OTHER, "server interrupted (test)")
        }
    }
}

/**
 * One take through the real use case and runner: AUTO mode with the server reachable, a server fake
 * as the first attempt, and a real [OnDeviceSttEngine] over [recognizer] as the phone attempt.
 */
internal class CancelRig(server: SttEngine, val recognizer: GatedRecognizer = GatedRecognizer()) {
    val loader: CountingLoader = CountingLoader(recognizer)
    val phone: OnDeviceSttEngine = OnDeviceSttEngine(loader)
    private val audio = FakeAudioSource()
    private val history = RecordingHistoryStore()

    private val dictate = DictateUseCase(
        settings = FakeSettingsStore(AppSettings(mode = SttMode.AUTO)),
        probe = FakeProbe(reachable = true),
        localEngine = phone,
        serverEngine = server,
        serverFormatter = CountingFormatter(),
        wavEncoder = FixedWavEncoder(),
        clock = fixedClock,
        ids = SequenceIds(),
        localFormatter = CountingFormatter(),
    )

    val runner: DictationRunner = DictationRunner(
        dictate,
        SendUseCase(FakeCommitter(), history),
        audio,
        DictationServiceController(SwitchPermission(true), RecordingLauncher()).also { it.adopt() },
        null,
    )

    /** Starts a take and delivers one frame of speech, so that the finish has audio to transcribe. */
    fun recordOneFrame() {
        check(runner.begin() == BeginResult.Recording) { "app: the cancel rig could not begin a take" }
        audio.deliver(speech())
    }

    /** Delivers one more frame of speech into the take that is recording. */
    fun speak() {
        audio.deliver(speech())
    }

    /** One request the phone engine can take, for a direct call after the take. */
    fun phoneRequest(): SttRequest = SttRequest(speech(), byteArrayOf(1, 2, 3), "small", "en")

    fun close() {
        phone.close()
    }
}
