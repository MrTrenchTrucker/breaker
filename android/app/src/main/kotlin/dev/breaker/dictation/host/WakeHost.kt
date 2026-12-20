package dev.breaker.dictation.host

import android.content.Context
import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.audio.MicCapture
import dev.breaker.dictation.audio.MicReleaseWatcher
import dev.breaker.dictation.commit.KeyboardProbeReadings
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.wiring.Background
import dev.breaker.dictation.wiring.PhraseFeedTap
import dev.breaker.dictation.wiring.PhraseSendHandler
import dev.breaker.dictation.wiring.WakeListening
import dev.breaker.dictation.wiring.appReleaseWatcher
import dev.breaker.dictation.wiring.keyboardAllowsListening

/**
 * The app's idle wake listening (ADR-056), bound to the phrase handler [phrase] as its idle gate.
 *
 * The idle microphone is a capture of its own over the root's one microphone source: idle listening and a
 * take never hold it at the same time, because a take's begin stops idle listening on the take worker
 * before it opens the microphone, and one source keeps the module's own-recording reading right for the
 * busy face (ADR-037). Each frame goes to the handler's idle word stream only; nothing is kept. The switch
 * is read from the settings at each check, and so is the keyboard condition for the spoken phrases' listen setting;
 * a take is running unless the runner is idle. The release watcher
 * is a second one of the app's, so the busy face's watcher is never started or stopped by idle listening.
 */
internal fun wakeListeningFor(
    context: Context,
    root: BreakerCompositionRoot,
    takeWorker: Background,
    main: MainLooperPost,
    phrase: PhraseSendHandler,
    onWake: () -> Unit,
): WakeListening {
    val watcher: MicReleaseWatcher by lazy { appReleaseWatcher(context) }
    var built: WakeListening? = null
    val capture = MicCapture(root.micSource, onTakeEnded = { failure -> built?.onMicEnded(failure) })
    val wake = WakeListening(
        handler = phrase,
        mic = PhraseFeedTap(capture) { phrase.idleStream() },
        switchOn = { root.settingsStore.load().wakeListening },
        takeIdle = { root.dictation.runner.sessionState == DictationState.IDLE },
        keyboardOk = { keyboardAllowsListening(root.settingsStore.load().voiceListenWhen, KeyboardProbeReadings.current()?.imeWindow ?: false) },
        background = takeWorker,
        main = main,
        delayed = main,
        watcher = { watcher },
        onWake = onWake,
    )
    built = wake
    phrase.idleGate = wake
    return wake
}
