package dev.breaker.dictation.wiring

import dev.breaker.dictation.updater.InstallResult
import java.util.concurrent.atomic.AtomicReference

/**
 * Carries the answers to an install request from the updater to the About wiring that is listening.
 *
 * Two listener slots are held: [listen] sets the install answer's listener, and [listenFinished] sets the
 * finish listener, which takes the status code of a session that ended. [release] clears both. All of them
 * are called on the main thread. [report] and [reportFinished] may be called from any thread. Each one posts
 * through [main], so the listener takes it on the main thread, and only if a listener is still set at that
 * moment. An answer or a finish with no listener set is dropped.
 *
 * [running] is the mark of the install call that runs. The end of that call travels the same way as an
 * answer: [listenEnded] sets its listener, [reportEnded] posts it and [release] clears it.
 */
internal class InstallAnswerRelay(
    private val main: MainPost,
    val running: InstallRunningMark = InstallRunningMark(),
) {
    private var listener: ((InstallResult) -> Unit)? = null
    private var finishListener: ((Int) -> Unit)? = null
    private var endListener: ((Boolean) -> Unit)? = null

    /** Sets the one listener; a listener set before is replaced. */
    fun listen(listener: (InstallResult) -> Unit) {
        this.listener = listener
    }

    /** Sets the one finish listener, which takes the installer's status code; a listener set before is replaced. */
    fun listenFinished(listener: (Int) -> Unit) {
        this.finishListener = listener
    }

    /** Sets the listener for the end of an install call, which takes whether the call threw; a listener set before is replaced. */
    fun listenEnded(listener: (Boolean) -> Unit) {
        this.endListener = listener
    }

    /** Clears every listener, so an answer, a finish or an end that arrives after this is dropped. */
    fun release() {
        listener = null
        finishListener = null
        endListener = null
    }

    /** Hands [result] to the listener on the main thread. */
    fun report(result: InstallResult) {
        main.post { listener?.invoke(result) }
    }

    /** Hands the installer's status code for a finished session to the finish listener on the main thread. */
    fun reportFinished(status: Int) {
        main.post { finishListener?.invoke(status) }
    }

    /** Hands the end of an install call to the end listener on the main thread; [threw] says whether the call threw. */
    fun reportEnded(threw: Boolean) {
        main.post { endListener?.invoke(threw) }
    }
}

/**
 * The app-wide mark of a running install call. It is held from the tap that starts the call until the call
 * returns or throws, and not while the system dialog is open. Any thread may call it.
 *
 * A screen that opens while the mark is held calls [watch], and [free] then tells the call that a screen
 * waits for its end. Each step is atomic, so a watcher always gets that end.
 */
internal class InstallRunningMark {
    private enum class State { FREE, HELD, WATCHED }

    private val state: AtomicReference<State> = AtomicReference(State.FREE)

    /** Whether an install call runs. */
    val held: Boolean get() = state.get() != State.FREE

    /** Takes the mark; false when it is held, and then nothing changes. */
    fun take(): Boolean = state.compareAndSet(State.FREE, State.HELD)

    /** Asks for the end of the running call; false when no call runs, and then no end follows. */
    fun watch(): Boolean = state.compareAndSet(State.HELD, State.WATCHED) || state.get() == State.WATCHED

    /** Frees the mark; true when a screen watches the call. */
    fun free(): Boolean = state.getAndSet(State.FREE) == State.WATCHED
}
