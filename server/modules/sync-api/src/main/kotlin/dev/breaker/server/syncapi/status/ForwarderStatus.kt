package dev.breaker.server.syncapi.status

import dev.breaker.server.syncapi.admin.ForwarderState
import java.time.Clock
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The state of the speech service whisper-server sends audio to, as the status route reports it. An answer is
 * kept for [KEEP_MS] (failures too) and one question runs at a time: callers that arrive together wait on the
 * lock and read the answer the first one got. [forget] drops the kept answer, for a setting that has changed.
 *
 * No caller waits longer than [WAIT_MS], the wait for the lock included; then the service is not reachable.
 * Whoever holds the lock lets go of it by the end of their own time, and the lock is given out in the order of
 * arrival, so a caller has the lock before their own time is over. This needs a [probe] that can be cancelled.
 *
 * [probe] and [clock] are injected so a test needs no socket. Any exception from the probe means not reachable;
 * a cancellation is rethrown and nothing is kept.
 */
internal class ForwarderStatus(
    private val url: String,
    private val probe: suspend (String) -> ForwarderState,
    private val clock: Clock,
) {
    companion object {
        const val KEEP_MS: Long = 10_000L

        /**
         * The app takes 5 seconds without an answer of the status route for a server that is down, and the
         * question to whisper-server takes up to 1 of them.
         */
        const val WAIT_MS: Long = 3_000L
    }

    private class Kept(val state: ForwarderState, val answeredAtMs: Long, val change: Int)

    private val lock = Mutex()
    private val changes = AtomicInteger(0)
    private var kept: Kept? = null

    suspend fun state(): ForwarderState {
        val arrivedNs = System.nanoTime()
        val waited = !lock.tryLock()
        if (waited) lock.lock()
        try {
            val waitedMs = if (waited) (System.nanoTime() - arrivedNs) / 1_000_000L else 0L
            return keptOrAsked(WAIT_MS - waitedMs)
        } finally {
            lock.unlock()
        }
    }

    /** Runs under the lock. [leftMs] is what is left of the caller's time. */
    private suspend fun keptOrAsked(leftMs: Long): ForwarderState {
        // Read before the question: an answer to a question that began before a change must not count after it.
        val change = changes.get()
        val known = kept
        if (known != null && known.change == change && clock.millis() - known.answeredAtMs in 0 until KEEP_MS) {
            return known.state
        }
        val answer = try {
            withTimeoutOrNull(leftMs) { probe(url) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            ForwarderState.NOT_REACHABLE
        }
        // A question that had less than the whole time says too little about the service to be kept.
        if (answer == null && leftMs < WAIT_MS) return ForwarderState.NOT_REACHABLE
        val state = answer ?: ForwarderState.NOT_REACHABLE
        kept = Kept(state, clock.millis(), change)
        return state
    }

    /** Makes the next [state] ask again. Does not wait for a question that is running. */
    fun forget() {
        changes.incrementAndGet()
    }
}
