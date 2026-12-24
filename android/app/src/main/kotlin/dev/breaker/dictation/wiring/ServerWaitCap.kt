package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttRequest
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.model.serverWaitMs
import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import dev.breaker.dictation.core.port.SttEngine
import java.util.concurrent.atomic.AtomicReference

/** The allowance added to the server wait: the phone decode may use what the server wait leaves, plus this. */
internal const val PHONE_ALLOWANCE_MS: Long = 60_000L

/**
 * The start of the latest server attempt and its wait, read by the phone decode's cap. Time comes in as
 * [nowMs] (the app's wall clock) so this file reads no clock itself. One immutable stamp sits in one
 * [AtomicReference]: no lock, no synchronized, no second field.
 *
 * [remainingMs] is live: it reads the clock at each call. [consumeRemainingMs] reads and clears the stamp in
 * one step, so a value from one attempt reaches one decode only.
 */
class ServerWaitHolder(private val nowMs: () -> Long) {
    private val state = AtomicReference<Stamp?>(null)

    private class Stamp(val startMs: Long, val waitMs: Long?)

    /**
     * Stamps the start of a server attempt with its wait: [serverWaitMs] of [waitSeconds] and [clipMs], the value the
     * engine ends the attempt by (null when there is no wait). Replaces any stamp.
     */
    fun begin(waitSeconds: Int?, clipMs: Long = 0L) {
        state.set(Stamp(nowMs(), waitSeconds?.let { serverWaitMs(it, clipMs) }))
    }

    /** Clears the stamp: no cap applies until the next server attempt begins. */
    fun clear() {
        state.set(null)
    }

    /** What is left of the wait plus the allowance, now; null when there is no stamp or no wait. May be negative. */
    fun remainingMs(): Long? = state.get()?.let { leftOf(it) }

    /** Reads and clears the stamp in one step: the same value [remainingMs] would give, or null. */
    fun consumeRemainingMs(): Long? = state.getAndSet(null)?.let { leftOf(it) }

    private fun leftOf(stamp: Stamp): Long? {
        val wait = stamp.waitMs ?: return null
        val elapsed = (nowMs() - stamp.startMs).coerceAtLeast(0L)
        return wait + PHONE_ALLOWANCE_MS - elapsed
    }
}

/**
 * Stamps the holder at the start of each server attempt, reads the wait at that moment through [wait], and
 * clears the stamp only when the server succeeds. A failure keeps the stamp, so the phone decode is capped
 * by the server attempt that failed. An exception from [inner] propagates unchanged and keeps the stamp.
 */
internal class StampingServerEngine(
    private val inner: SttEngine,
    private val holder: ServerWaitHolder,
    private val wait: () -> Int?,
) : SttEngine {
    override fun transcribe(request: SttRequest): SttResult {
        holder.begin(wait(), request.durationMs)
        val result = inner.transcribe(request)
        if (result is SttResult.Success) holder.clear()
        return result
    }
}

/**
 * The audio the take starts from. [AudioSource.start] clears the holder first, so every take, LOCAL or AUTO,
 * begins with no stamp left over from an earlier take. [stop] passes through and never clears.
 */
internal class ClearOnStartAudio(
    private val inner: AudioSource,
    private val holder: ServerWaitHolder,
) : AudioSource {
    override fun start(listener: AudioListener) {
        holder.clear()
        inner.start(listener)
    }

    override fun stop() {
        inner.stop()
    }
}
