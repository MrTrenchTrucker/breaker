package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.ConnectivityProbe
import dev.breaker.dictation.core.port.SttEngine
import dev.breaker.dictation.service.DictationServiceController
import org.junit.Assert.assertEquals

/**
 * A server fake that runs [advance] on the test's clock when it is asked, then fails: the way a server wait
 * runs out after the clock has moved on.
 */
internal class ClockAdvancingFailingServer(private val advance: () -> Unit) : SttEngine {
    var calls: Int = 0
        private set

    override fun transcribe(request: SttRequest): SttResult {
        calls += 1
        advance()
        return SttResult.failure(SttError.OTHER, "server down (test)")
    }
}

/**
 * A real [DictationComponent] in the given mode with a [probe] that is reachable when none is given, the real [serverWait] holder, and fake
 * engines. Built the way [Built] is, with the one difference that the holder is passed by name, as the
 * composition root passes it.
 */
internal class ServerWaitRig(
    mode: SttMode,
    server: SttEngine,
    val phone: SttEngine,
    val serverWait: ServerWaitHolder,
    probe: ConnectivityProbe = FakeProbe(reachable = true),
) {
    val mic = ScriptedMic()
    val launcher = RecordingLauncher()
    val controller = DictationServiceController(SwitchPermission(true), launcher)
    val component = DictationComponent(
        settings = FakeSettingsStore(AppSettings(mode = mode)),
        history = RecordingHistoryStore(),
        clock = fixedClock,
        ids = SequenceIds(),
        probe = probe,
        localEngine = phone,
        serverEngine = server,
        localFormatter = CountingFormatter(),
        serverFormatter = CountingFormatter(),
        wavEncoder = FixedWavEncoder(),
        committer = FakeCommitter(),
        micSource = mic,
        controller = controller,
        serverWait = serverWait,
    )
    val runner = component.runner

    init {
        controller.adopt()
    }

    /** Starts a take and waits, bounded, until the microphone has handed over its first block of sound. */
    fun listen() {
        assertEquals("app: the scripted capture should start", BeginResult.Recording, runner.begin())
        awaitBounded("the capture to read twice", mic.secondReadEntered)
    }

    fun close() {
        component.close()
    }
}
