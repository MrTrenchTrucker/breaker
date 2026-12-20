package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicReleaseWatcher
import dev.breaker.dictation.core.model.DictationState

/** A release watcher the test drives: it counts starts and stops and keeps the free callback. */
internal class WakeFakeWatcher : MicReleaseWatcher {
    var starts: Int = 0
        private set
    var stops: Int = 0
        private set
    var free: (() -> Unit)? = null
        private set

    override fun start(onFree: () -> Unit) {
        starts += 1
        free = onFree
    }

    override fun stop() {
        stops += 1
        free = null
    }

    /** Reports the microphone free, as the platform's callback would on main. */
    fun reportFree() {
        free?.invoke()
    }
}

/** Idle wake listening over a real phrase handler, with manual queues, a fake idle microphone and no real time. */
internal class WakeRig(answers: Boolean = true) {
    val background = ManualBackground()
    val main = ManualMain()
    val delayed = FakeDelayedPost()
    val watcher = WakeFakeWatcher()
    val streams = PhraseFakeStreams(answers)
    val triggers: MutableList<PhraseFakeTrigger> = ArrayList()
    val handler = PhraseSendHandler(background, main, streams) { _ -> PhraseFakeTrigger().also { triggers.add(it) } }
    val mic = FakeAudioSource()
    val log: MutableList<String> = ArrayList()
    var switchOn: () -> Boolean = { true }
    var keyboardOk: () -> Boolean = { true }
    val take = PhraseFakeTake()
    var wakes: Int = 0

    /** The idle microphone's stop count at each post to main, so a post made before the let-go shows. */
    val micStopsAtPost: MutableList<Int> = ArrayList()
    private val countingMain = object : MainPost {
        override fun post(block: () -> Unit) {
            micStopsAtPost.add(mic.stops)
            main.post(block)
        }
    }
    val wake = WakeListening(
        handler = handler,
        mic = mic,
        switchOn = { switchOn() },
        takeIdle = { take.sessionState == DictationState.IDLE },
        keyboardOk = { keyboardOk() },
        background = background,
        main = countingMain,
        delayed = delayed,
        watcher = { watcher },
        onWake = { wakes += 1; log.add("wake") },
    ).also { handler.idleGate = it }
    val port = PhraseTakePort(take, handler) {}

    init {
        mic.onStop = { log.add("mic stop") }
    }

    /** Runs the take worker and main until both are empty. */
    fun settle() {
        var passes = 0
        while (background.pending > 0 || main.pending > 0) {
            passes += 1
            check(passes < 100) { "app: the wake rig did not settle" }
            background.runAll()
            main.drain()
        }
    }

    fun armed(): WakeRig {
        wake.onArmedChanged(true)
        settle()
        return this
    }

    /** The idle detector that runs now, the last one made. */
    fun idleTrigger(): PhraseFakeTrigger = triggers.last()
}
