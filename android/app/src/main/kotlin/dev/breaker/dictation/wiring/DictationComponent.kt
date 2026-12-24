package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicCapture
import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.audio.MicSource
import dev.breaker.dictation.commit.TakeStartAnchor
import dev.breaker.dictation.commit.adapter.CommitServices
import dev.breaker.dictation.core.port.Clock
import dev.breaker.dictation.core.port.ConnectivityProbe
import dev.breaker.dictation.core.port.Formatter
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.core.port.TextCommitter
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.core.usecase.DictateUseCase
import dev.breaker.dictation.core.usecase.SendUseCase
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.DisarmReason
import dev.breaker.dictation.service.ReportingMicSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job

/**
 * The dictation parts built from their ports: the capture over [micSource], the two core use cases
 * and the [runner] that drives them.
 *
 * The microphone is wrapped so the runner hears when it stops by itself. The wrapper is created
 * before the runner, so it reaches the runner through a holder that is filled right after the
 * runner is built; an end reported before then is ignored.
 *
 * It also tells the runner when the microphone service ends on its own, so a capture never goes on
 * without the service. Whoever owns the component closes it, or binds it to a scope with [bindTo].
 * Closing drops any dictation under way, switches the microphone service off and stops that listening.
 */
class DictationComponent(
    settings: SettingsStore,
    history: HistoryStore,
    clock: Clock,
    ids: IdSource,
    probe: ConnectivityProbe,
    localEngine: SttEngine,
    serverEngine: SttEngine,
    localFormatter: Formatter,
    serverFormatter: Formatter,
    wavEncoder: WavEncoder,
    committer: TextCommitter,
    micSource: MicSource,
    private val controller: DictationServiceController,
    private val onTakeEnded: () -> Unit = {},
    private val onMicTaken: () -> Unit = {},
    /** Takes the level of each microphone frame; the frames themselves go on unchanged. */
    private val levelSink: LevelSink = LevelSink {},
    /**
     * Takes a device failure (the microphone failed in the middle of a take). It gets the fallback that
     * the take end runs; without a handler the fallback runs at once.
     */
    private val onDeviceFailure: ((() -> Unit) -> Unit)? = null,
    /** The spoken-send slot: its word stream is offered each microphone frame, and each end of a take stops its detector. */
    private val phrase: PhraseSlot = PhraseSlot(),
    /**
     * Stamps each server attempt and caps the phone decode after it. Production passes the app's real holder
     * (the composition root does, by name). The default exists only for the four test call sites; that
     * production passes the real holder is pinned by `ServerWaitWiringGateTest`.
     */
    serverWait: ServerWaitHolder = ServerWaitHolder { 0L },
    /** True in Auto mode with no phone model to take over; the runner adds it to a failed take's line. */
    private val noPhoneModel: () -> Boolean = { false },
    /** True when the audio of a failed take is kept in memory for one retry: the answer of the record gate's one rule. */
    private val keepFailedServerTake: () -> Boolean = { false },
    /** The server address in use, read when a take begins; a kept take belongs to it. */
    serverAddress: () -> String = { "" },
) : AutoCloseable {

    private val runnerHolder = AtomicReference<DictationRunner?>(null)
    private val closed = AtomicBoolean(false)

    /** The runner that drives the dictation. */
    val runner: DictationRunner

    init {
        // The wrapper reports at most once; the take end is routed below through MicCapture's
        // take-end hook, which routes a taken failure to the take hook and any other end down
        // the classic capture-ended path. The report here stays reported but no longer forwards.
        val reporting = ReportingMicSource(micSource) {}
        val kept = KeptTake({ clock.nowEpochMillis() }, { settings.load().mode }, serverAddress = serverAddress)
        val dictate = DictateUseCase(
            settings = settings,
            probe = probe,
            localEngine = localEngine,
            serverEngine = StampingServerEngine(OwnTakeEngine(serverEngine, kept::accountLeft), serverWait) { clampedServerWait(settings.load().serverWaitSeconds) },
            serverFormatter = serverFormatter,
            wavEncoder = wavEncoder,
            clock = clock,
            ids = ids,
            localFormatter = localFormatter,
            remainingPhoneMs = serverWait::remainingMs,
        )
        dictate.onFailedAudio = { audio -> if (keepFailedServerTake()) kept.keep(audio) }
        val built = DictationRunner(
            dictate,
            SendUseCase(committer, history),
            ClearOnStartAudio(PhraseFeedTap(LevelTap(
                MicCapture(
                    reporting,
                    onTakeEnded = { failure ->
                        if (failure != null) phrase.onTakeEnded()
                        when {
                            failure == null -> {}  // a user stop or a stop without a failure is not a take end
                            (failure as? MicSourceException)?.reason == MicSourceException.Reason.MICROPHONE_TAKEN ->
                                onMicTaken()
                            else -> {  // a device failure, a null-reason failure, any other throwable
                                val fallback: () -> Unit = {
                                    runnerHolder.get()?.onCaptureEnded()
                                    onTakeEnded()
                                }
                                val handler: ((() -> Unit) -> Unit)? = onDeviceFailure
                                if (handler != null) handler(fallback) else fallback()
                            }
                        }
                    },
                ),
                levelSink,
            ), { phrase.currentStream() }), serverWait),
            controller,
            reporting,
            takeStart = object : TakeStartRecorder {
                override fun capture() {
                    try {
                        CommitServices.takeStartCapture().capture()
                    } catch (t: Throwable) {
                        // The build can throw before the capture's own guard exists: the hopper
                        // asks for the main looper, which a plain JVM test has not got. Fail
                        // closed the same way the capture does, so the take still records and
                        // its commit takes the no-field clipboard path.
                        TakeStartAnchor.capture(null)
                        if (t is Error) throw t
                    }
                }
                override fun generation() = TakeStartAnchor.generation()
                override fun clearIf(generation: Long) = TakeStartAnchor.clearIfGeneration(generation)
                override fun clear() { TakeStartAnchor.clear() }
            },
        )
        built.kept = kept
        built.noPhoneModel.set(noPhoneModel)
        runnerHolder.set(built)
        runner = built
        controller.setEndedListener { runnerHolder.get()?.onServiceEnded(); phrase.onTakeEnded() }
    }

    /**
     * Drops any dictation under way and switches the microphone service off. Safe to call again: only
     * the first call does anything.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        phrase.onTakeEnded()
        try {
            runner.cancel()
        } catch (e: Exception) {
            // The service is switched off below whatever happened to the dictation.
        }
        controller.disarm(DisarmReason.OWNER_CLOSED)
        controller.setEndedListener(null)
    }

    /**
     * Closes this component when [scope] ends. A scope without a job never ends, so it is refused
     * by name. The handle removes the binding.
     */
    fun bindTo(scope: CoroutineScope): DisposableHandle {
        val job = scope.coroutineContext[Job]
        require(job != null) { "bindTo needs a scope that has a job, or it can never end" }
        return job.invokeOnCompletion { close() }
    }
}
