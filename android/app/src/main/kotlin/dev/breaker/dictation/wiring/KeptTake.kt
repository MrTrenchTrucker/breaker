package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** What the slot holds, as the tile asks it. */
enum class KeptState { NONE, KEPT, TOO_LONG }

/** The two lines the tile shows for a failed take whose audio is kept, or too long to keep. */
object KeptSentences {
    const val KEPT: String = "Sending to the server failed. Tap here to send your last recording again."
    const val TOO_LONG: String = "Sending to the server failed. Your recording was too long to keep."
}

/**
 * The audio of the last take that failed with no phone model, kept IN MEMORY ONLY so one explicit tap can
 * send it again. One slot, one process: it is never written to a file, a bundle, the history or the sync
 * queue, never logged, and nothing here outlives the process.
 *
 * - A take longer than [maxSamples] is not kept ([state] says [KeptState.TOO_LONG]).
 * - It ends, and the array is overwritten with zeros, when a newer take begins, a retry succeeds, the user
 *   signs out or cancels, the service goes off, the routing mode differs from the one at the keep, or the
 *   take is older than [maxAgeMs] (checked each time it is asked).
 * - A retry that fails again keeps the SAME array and the time of the first keep, so no audio lives past
 *   [maxAgeMs] in total.
 * - An array a retry is using is not zeroed under it: it is zeroed when the retry ends.
 *
 * Every member is safe from any thread.
 */
class KeptTake(
    private val nowMs: () -> Long,
    private val mode: () -> SttMode,
    private val maxSamples: Int = MAX_SAMPLES,
    private val maxAgeMs: Long = MAX_AGE_MS,
) {
    private class Kept(val audio: FloatArray, val atMs: Long, val mode: SttMode)

    private val slot = AtomicReference<Kept?>(null)
    private val inRetry = AtomicReference<FloatArray?>(null)
    private val tooLong = AtomicBoolean(false)

    /** Keeps [audio] of a failed take. The same array again (a failed retry) changes nothing. */
    fun keep(audio: FloatArray) {
        val old = slot.get()
        if (audio.isEmpty() || old?.audio === audio) return
        if (audio.size > maxSamples) {
            clear()
            tooLong.set(true)
            return
        }
        wipe(slot.getAndSet(Kept(audio, nowMs(), modeNow())))
        tooLong.set(false)
    }

    /** Whether a take is kept, was too long to keep, or there is nothing. */
    fun state(): KeptState = when {
        current() != null -> KeptState.KEPT
        tooLong.get() -> KeptState.TOO_LONG
        else -> KeptState.NONE
    }

    /** The kept audio for a retry, marked as in use, or null when nothing is kept. Pair with [endRetry]. */
    fun beginRetry(): FloatArray? {
        val kept = current() ?: return null
        inRetry.set(kept.audio)
        return kept.audio
    }

    /** The retry is over: an array that left the slot meanwhile is zeroed now. */
    fun endRetry() {
        val used = inRetry.getAndSet(null) ?: return
        if (slot.get()?.audio !== used) used.fill(0.0f)
    }

    /** Drops the kept take and overwrites it with zeros. */
    fun clear() {
        wipe(slot.getAndSet(null))
        tooLong.set(false)
    }

    private fun current(): Kept? {
        val kept = slot.get() ?: return null
        val age = nowMs() - kept.atMs
        if (age < 0L || age > maxAgeMs || modeNow() != kept.mode) {
            clear()
            return null
        }
        return kept
    }

    private fun modeNow(): SttMode = try {
        mode()
    } catch (e: Exception) {
        SttMode.LOCAL
    }

    private fun wipe(kept: Kept?) {
        if (kept != null && inRetry.get() !== kept.audio) kept.audio.fill(0.0f)
    }

    companion object {
        /** 120 seconds at 16,000 samples a second: at most 7,680,000 bytes of audio are kept. */
        const val MAX_SAMPLES: Int = 1_920_000

        /** Five minutes. */
        const val MAX_AGE_MS: Long = 300_000L
    }
}
