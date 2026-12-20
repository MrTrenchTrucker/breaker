package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicReleaseWatcher
import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.port.SettingsStore
import java.util.concurrent.atomic.AtomicInteger

/** How long the microphone must have been free before idle listening starts again after a yield (F37). */
internal const val WAKE_FREE_FOR_MS: Long = 30_000L

/**
 * The keyboard condition of idle listening: true for [VoiceListenWhen.ALWAYS]; for [VoiceListenWhen.KEYBOARD_ONLY]
 * it is true only while [keyboardUp] is true.
 */
internal fun keyboardAllowsListening(listenWhen: VoiceListenWhen, keyboardUp: Boolean): Boolean =
    listenWhen != VoiceListenWhen.KEYBOARD_ONLY || keyboardUp

/**
 * Idle "Breaker Breaker" wake listening (ADR-056): between takes, while the service is armed and the
 * Voice control switch is on, the idle microphone [mic] is open for the phrase handler's idle word stream
 * only, and the wake phrase shows the tile and begins a take through [onWake].
 *
 * Its state lives on the take worker [background]: every change is submitted there and decided by one
 * check, so it runs in order with the take's begin, which stops idle listening first ([pause]). It runs
 * only when the service is armed, the switch is on ([switchOn], read at each check), no take runs
 * ([takeIdle]), the keyboard condition holds ([keyboardOk], read at each check: with the keyboard-only setting
 * for the spoken phrases it holds only while the keyboard is up) and the handler has a word stream (the keyword
 * model is installed). Nothing heard is kept.
 *
 * When the idle microphone is taken by another app or a call, or cannot be opened, it stops and waits:
 * the release watcher [watcher] reports on main when the microphone is free, each such report starts a
 * new count of [WAKE_FREE_FOR_MS] on [delayed], and the count's end lets idle listening start again. A take
 * cut because the microphone was taken waits the same way ([yieldForTake]). Switching off ends the wait.
 *
 * [onWake] runs on main, after idle listening has let go of the microphone.
 */
internal class WakeListening(
    private val handler: PhraseSendHandler,
    private val mic: AudioSource,
    private val switchOn: () -> Boolean,
    private val takeIdle: () -> Boolean,
    private val keyboardOk: () -> Boolean = { true },
    private val background: Background,
    private val main: MainPost,
    private val delayed: DelayedPost,
    private val watcher: () -> MicReleaseWatcher,
    private val onWake: () -> Unit,
    private val marker: () -> WakeMarker = { WakeMarkerSlot.current },
) : IdleGate {
    // Take worker only.
    private var armed: Boolean = false
    private var yielded: Boolean = false
    private var listening: Boolean = false

    /** Counts the starts of the idle microphone, so an end reported by an earlier start is told apart. */
    private val starts: AtomicInteger = AtomicInteger(0)

    // Main only.
    private var watching: Boolean = false
    private var count: PostHandle? = null

    /** The service went on or off. Any thread. Switching off stops idle listening and ends any wait. */
    fun onArmedChanged(on: Boolean) = submit {
        armed = on
        if (!on) {
            yielded = false
            post { endWatch() }
        }
        check()
    }

    /** Check again whether idle listening should run: the switch, the model or the take may have changed. Any thread. */
    override fun nudge() = submit { check() }

    /** Starts idle listening again when it runs, so a changed sensitivity level reaches the running idle run. Any thread. */
    fun restart() = submit {
        if (listening) stopListening()
        check()
    }

    /** Stops idle listening now. Take worker only: a take's begin calls it before it opens the microphone. */
    override fun pause() {
        if (listening) stopListening()
    }

    /** A take was cut because the microphone was taken: idle listening waits for a free microphone. Any thread. */
    override fun yieldForTake() = submit { if (listening) stopListening(); yieldNow() }

    /** The idle microphone ended by itself with [failure] (null for a stop). Called on its dispatch thread. */
    fun onMicEnded(failure: Throwable?) {
        if (failure == null) return
        val start: Int = starts.get()
        submit {
            if (listening && starts.get() == start) {
                stopListening()
                yieldNow()
            }
        }
    }

    /** The one check, on the take worker: start or stop idle listening to match what it needs. */
    private fun check() {
        val want: Boolean = armed && !yielded && ask(switchOn) && ask(takeIdle) && ask(keyboardOk)
        if (want && !listening) startListening() else if (!want && listening) stopListening()
    }

    private fun startListening() {
        var started = false
        try {
            marker().markPending()
            if (!handler.startIdle { onWakeHeard() }) return
            starts.incrementAndGet()
            try {
                mic.start(AudioListener { })
                listening = true
                started = true
                survive()
            } catch (e: Exception) {
                handler.stopIdle()
                yieldNow()
            }
        } finally {
            if (!started) marker().markSurvived()
        }
    }

    /** Clears the marker [WAKE_SURVIVE_MS] later, unless a later start has been made since, which has its own timer. */
    private fun survive() {
        val attempt: Int = starts.get()
        marker().markSurvivedAfter(WAKE_SURVIVE_MS) { starts.get() == attempt }
    }

    private fun stopListening() {
        listening = false
        try {
            mic.stop()
        } catch (e: Exception) {
            // The capture records its own failure; idle listening is off either way.
        }
        handler.stopIdle()
    }

    /**
     * The wake phrase was heard (the handler already stopped the idle run): let go of the microphone, then wake.
     * The switch is read again here, so a wake heard after Voice control was turned off starts no take.
     */
    private fun onWakeHeard() {
        if (!listening) return
        stopListening()
        if (ask(switchOn)) post { onWake() }
    }

    private fun yieldNow() {
        yielded = true
        post { beginWatch() }
    }

    // Main only, from here down.

    private fun beginWatch() {
        if (watching) return
        watching = true
        try {
            watcher().start { restartCount() }
        } catch (e: RuntimeException) {
            // No reading: idle listening waits until the service is switched off and on again.
        }
    }

    private fun restartCount() {
        if (!watching) return
        count?.cancel()
        count = try {
            delayed.postDelayed(WAKE_FREE_FOR_MS) { countDone() }
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun countDone() {
        count = null
        endWatch()
        submit { yielded = false; check() }
    }

    private fun endWatch() {
        try {
            count?.cancel()
        } catch (e: RuntimeException) {
            // The count is dropped below either way.
        }
        count = null
        if (!watching) return
        watching = false
        try {
            watcher().stop()
        } catch (e: RuntimeException) {
            // The watcher stays registered at worst; its reports are ignored while not watching.
        }
    }

    private fun ask(read: () -> Boolean): Boolean =
        try {
            read()
        } catch (e: Exception) {
            false
        }

    private fun submit(block: () -> Unit) {
        try {
            background.submit(block)
        } catch (e: Exception) {
            // The take worker refused; the next change or take end checks again.
        }
    }

    private fun post(block: () -> Unit) {
        try {
            main.post(block)
        } catch (e: Exception) {
            // Main refused; nothing else can run the block.
        }
    }
}

/**
 * Wraps a [SettingsStore] and calls [onWakeSwitchChanged] with the new value only when a save changed the
 * Voice control switch, [onSensitivityChanged] only when a save changed the Voice control level, and
 * [onListenWhenChanged] only when a save changed the Voice control listen setting.
 * [load] passes through; a throwing save calls nothing and the exception passes on.
 */
internal class WakeSwitchSettingsStore(
    private val delegate: SettingsStore,
    private val onSensitivityChanged: () -> Unit = {},
    private val onListenWhenChanged: () -> Unit = {},
    private val onWakeSwitchChanged: (Boolean) -> Unit,
) : SettingsStore {
    override fun load(): AppSettings = delegate.load()

    override fun save(settings: AppSettings) {
        val before: AppSettings = delegate.load()
        delegate.save(settings)
        if (settings.wakeListening != before.wakeListening) onWakeSwitchChanged(settings.wakeListening)
        if (settings.voiceSensitivity != before.voiceSensitivity) onSensitivityChanged()
        if (settings.voiceListenWhen != before.voiceListenWhen) onListenWhenChanged()
    }
}
