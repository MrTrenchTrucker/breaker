package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.Clock

/**
 * The foreground rule of the service-status ask (ADR-044).
 *
 * The ask happens only while the launcher activity is resumed: one ask on every onResume, then one
 * every [INTERVAL_MS] while it stays resumed. The ask runs on [background], never on the caller's
 * thread, and its answer comes back through [main]. onPause takes the queued block back, and an
 * answer that arrives after a pause, or after a newer resume, is not handed on. A resume while an
 * ask is in flight starts no second one. [asked] — the caller's gate (sync on, a live session, an
 * address configured) — decides whether a resume asks at all. There is no scheduler, no alarm, no
 * WorkManager and no service: the only wake-up is one block the injected [DelayedPost] queues, and
 * the clock is the authority on whether the two hours have passed.
 */
internal class ServiceStatusSchedule(
    private val asker: ServiceStatusAsker,
    private val asked: () -> Boolean,
    private val background: Background,
    private val main: MainPost,
    private val post: DelayedPost,
    private val clock: Clock,
    private val onAnswer: (ServiceStatusAnswer) -> Unit,
) {
    private var resumed: Boolean = false
    private var generation: Int = 0
    private var inFlight: Boolean = false
    private var pending: PostHandle? = null
    private var lastAskAt: Long = 0L

    /** The launcher activity came to the foreground: a new generation, and one ask unless an ask is in flight. */
    fun onResume() {
        if (resumed) return
        resumed = true
        generation++
        if (asked() && !inFlight) askNow()
    }

    /** The launcher activity left the foreground: the queued block is taken back. */
    fun onPause() {
        resumed = false
        pending?.cancel()
        pending = null
    }

    private fun askNow() {
        lastAskAt = clock.nowEpochMillis()
        inFlight = true
        val asking = generation
        try {
            background.submit { askOnBackground(asking) }
        } catch (failure: Throwable) {
            inFlight = false
            throw failure
        }
    }

    /**
     * The background block. A RuntimeException from the asker becomes a failed answer. An Error is not
     * caught here, and the failed answer is posted to the main thread before the Error propagates.
     */
    private fun askOnBackground(asking: Int) {
        var answer: ServiceStatusAnswer = ServiceStatusAnswer.Failed
        try {
            answer = asker.ask()
        } catch (_: RuntimeException) {
            // The asker promises never to throw. A throw is a failed ask, and it stops at this boundary.
        } finally {
            main.post { deliver(asking, answer) }
        }
    }

    /**
     * On the main thread, when an ask is over: the answer is shown only to the resume that asked, and
     * the next ask is armed while the launcher is resumed.
     */
    private fun deliver(asking: Int, answer: ServiceStatusAnswer) {
        inFlight = false
        if (!resumed) return
        if (asking == generation) onAnswer(answer)
        arm()
    }

    /** Queues the next ask [INTERVAL_MS] after the last one, by the clock. */
    private fun arm() {
        pending = post.postDelayed(askAt() - clock.nowEpochMillis()) { tick() }
    }

    /** The queued block: ask again only once the clock has reached the two-hour mark, and never while an ask is in flight. */
    private fun tick() {
        pending = null
        if (!resumed) return
        if (clock.nowEpochMillis() < askAt()) {
            arm()
            return
        }
        if (!inFlight) askNow()
    }

    private fun askAt(): Long = lastAskAt + INTERVAL_MS

    private companion object {
        /** The re-ask interval while resumed: two hours. */
        const val INTERVAL_MS: Long = 2 * 60 * 60 * 1000L
    }
}
