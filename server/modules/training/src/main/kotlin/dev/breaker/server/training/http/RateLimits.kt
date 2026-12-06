package dev.breaker.server.training.http

import java.time.Clock
import java.util.concurrent.atomic.AtomicReference

/**
 * The route groups that share a per-account budget (ADR-057, proposed; ADR-041's shape: a fixed
 * 60 s window, 429 with Retry-After in whole seconds, a fixed body). The numbers are defaults,
 * not measured: about three times what one training round of the phone needs (20 + 20 uploads,
 * one start, a poll every few seconds).
 */
internal enum class Bucket(val perMinute: Int) {
    /** PUT /v1/training/samples/{kind}/{sample_id} */
    UPLOAD(60),

    /** POST /v1/training/jobs */
    START(10),

    /** GET /v1/training/jobs/{job_id} and its /model */
    READ(120),

    /** DELETE /v1/training/samples and DELETE /v1/training/model */
    DELETE(10),
}

/** What [RateLimits.allow] answered. */
internal sealed interface LimitAnswer {
    data object Allowed : LimitAnswer
    data class Refused(val retryAfterSeconds: Int) : LimitAnswer
}

/**
 * Per-account, per-[Bucket] fixed-window counters, held in memory (whisper-server's UserRateLimit
 * shape). The window opens at the first counted request; a refused request is not counted and
 * does not move the window. Windows older than a minute are dropped, so the map does not grow.
 * State moves through one compare-and-set loop; the clock is injected so tests never wait.
 */
internal class RateLimits(private val clock: Clock, private val caps: (Bucket) -> Int = { it.perMinute }) {
    private data class Key(val bucket: Bucket, val accountId: Long)
    private data class Window(val startMs: Long, val count: Int)

    private val state = AtomicReference<Map<Key, Window>>(emptyMap())

    fun allow(bucket: Bucket, accountId: Long): LimitAnswer {
        val key = Key(bucket, accountId)
        val cap = caps(bucket)
        while (true) {
            val now = clock.millis()
            val current = state.get()
            val pruned = current.filterValues { now - it.startMs < WINDOW_MS }
            val window = pruned[key]
            val (next, answer) = when {
                window == null -> (pruned + (key to Window(now, 1))) to LimitAnswer.Allowed
                window.count < cap -> (pruned + (key to window.copy(count = window.count + 1))) to LimitAnswer.Allowed
                else -> {
                    val leftMs = WINDOW_MS - (now - window.startMs)
                    val seconds = ((leftMs + 999) / 1000).coerceIn(1, 3600).toInt()
                    pruned to LimitAnswer.Refused(seconds)
                }
            }
            if (state.compareAndSet(current, next)) return answer
        }
    }

    /** Live windows, so a test can show the map does not grow. */
    fun size(): Int = state.get().size

    private companion object {
        const val WINDOW_MS = 60_000L
    }
}
