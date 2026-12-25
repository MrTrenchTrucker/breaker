package dev.breaker.server.modelmirror

import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** When the runs come: soon after the start, then once a day, or every hour while a model has no copy. */
internal object MirrorSchedule {
    val FIRST_DELAY: Duration = Duration.ofMinutes(2)
    val RETRY_INTERVAL: Duration = Duration.ofHours(1)
    val INTERVAL: Duration = Duration.ofHours(24)

    /**
     * Clears up at once, then runs for ever until the coroutine is cancelled. Each wait begins at the end of a run.
     * A run that throws is one [log] line with the class name only, and the next run still comes. [pause] is the
     * seam for a test, so no test waits.
     */
    suspend fun runForever(
        mirror: MirrorRun,
        log: (String) -> Unit = ::println,
        pause: suspend (Duration) -> Unit = { delay(it.toMillis()) },
    ) {
        guarded(log) { mirror.prepare() }
        pause(FIRST_DELAY)
        while (true) {
            guarded(log) { mirror.run() }
            pause(if (copyMissing(mirror)) RETRY_INTERVAL else INTERVAL)
        }
    }

    // A store that cannot be read counts as a missing copy.
    private fun copyMissing(mirror: MirrorRun): Boolean =
        try {
            mirror.someEntryHasNoCopy()
        } catch (_: MirrorFailure) {
            true
        }

    private inline fun guarded(log: (String) -> Unit, action: () -> Unit) {
        try {
            action()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            log("model-mirror run FAILED ${failure::class.simpleName ?: "Throwable"}")
        }
    }
}
