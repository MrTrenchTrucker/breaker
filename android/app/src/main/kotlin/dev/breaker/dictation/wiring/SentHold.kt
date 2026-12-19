package dev.breaker.dictation.wiring

/** How long the phone-written look (SENT_LOCAL) stays before it settles to the armed look. */
internal const val SENT_LOCAL_HOLD_MS: Long = 6_000L

/**
 * The timed hold of the phone-written look. [start] queues [settle] for [delayMs] on [delayed], and the settle runs only
 * while [current] returns the value received as [take]; [cancel] takes the queued settle back. Main thread only.
 */
internal class SentHold(private val delayed: DelayedPost) {
    private var handle: PostHandle? = null

    fun start(delayMs: Long, take: Int, current: () -> Int, settle: () -> Unit) {
        cancel()
        handle = delayed.postDelayed(delayMs) { if (current() == take) settle() }
    }

    fun cancel() {
        handle?.cancel()
        handle = null
    }
}
