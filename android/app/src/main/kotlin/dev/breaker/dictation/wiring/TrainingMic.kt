package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The microphone of one training sample: an [AudioSource] around the real one that makes a sample a take-like use of
 * the microphone (ADR-056 rule 7, ADR-029).
 *
 * Before the source starts, [beforeUse] runs, so idle listening lets go of the microphone first. When the sample is
 * over (stop), or the source failed to start, [afterUse] runs, so idle listening may come back. When the source
 * reports that another app or a call holds the microphone, [afterTaken] runs instead, so idle listening waits for the
 * free microphone as a take does. The app passes the take path's own three calls (`beforeBegin`, `afterTake`,
 * `afterTaken` of the phrase send handler), so a sample and a take share one rule and run on the take worker.
 *
 * [afterUse] runs once per start, however many times stop is called. A source that ends by itself because the
 * microphone was taken is reported through [onTakeEnded], which the app hands to the capture's end callback; the
 * stop that follows then runs [afterUse] as usual. Built and unit-tested, not tried on a phone; TrainingWiring builds it.
 */
internal class TrainingMic(
    private val source: AudioSource,
    private val beforeUse: () -> Unit,
    private val afterUse: () -> Unit,
    private val afterTaken: () -> Unit,
) : AudioSource {

    private val held = AtomicBoolean(false)
    private val startFailure = AtomicReference<Throwable?>(null)
    private val endFailure = AtomicReference<Throwable?>(null)

    override fun start(listener: AudioListener) {
        startFailure.set(null)
        endFailure.set(null)
        beforeUse()
        held.set(true)
        try {
            source.start(listener)
        } catch (failure: Throwable) {
            startFailure.set(failure)
            release(isTaken(failure))
            throw failure
        }
    }

    override fun stop() {
        try {
            source.stop()
        } finally {
            release(false)
        }
    }

    /** The capture ended: when it ended because another app holds the microphone, idle listening waits for it to be free. */
    fun onTakeEnded(failure: Throwable?) {
        endFailure.set(failure)
        if (isTaken(failure)) afterTaken()
    }

    /** The failure the last start ended with, or null when that start did not fail. */
    fun lastStartFailure(): Throwable? = startFailure.get()

    /** The failure the last capture ended with, or null when it ended cleanly. */
    fun lastEndFailure(): Throwable? = endFailure.get()

    private fun release(taken: Boolean) {
        if (!held.getAndSet(false)) return
        if (taken) afterTaken() else afterUse()
    }

    private fun isTaken(failure: Throwable?): Boolean =
        (failure as? MicSourceException)?.reason == MicSourceException.Reason.MICROPHONE_TAKEN
}

/**
 * Hands the capture's end callback to the microphone hook. The screens build it, bind it to the hook and give it to
 * the capture; a delivered failure reaches [TrainingMic.onTakeEnded] only when a callback is bound, and does
 * nothing otherwise.
 */
internal class TakeEndHandoff {
    private var end: ((Throwable?) -> Unit)? = null

    /** Stores the callback a delivered failure runs. */
    fun bind(end: (Throwable?) -> Unit) {
        this.end = end
    }

    /** Runs the bound callback with [failure]; does nothing when no callback is bound. */
    fun deliver(failure: Throwable?) {
        end?.invoke(failure)
    }
}
