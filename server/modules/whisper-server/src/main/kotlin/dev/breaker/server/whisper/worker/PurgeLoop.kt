package dev.breaker.server.whisper.worker

import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Deletes finished job rows past their result window: once at start, then once after every
 * [INTERVAL]. It runs beside the queue worker, as a child of the worker job, so the shutdown that
 * cancels and joins the worker job stops it too.
 *
 * A purge that throws is only a missed tick: the next tick tries again, so a store outage never
 * ends the loop. One line is logged for a failed tick: the exception class name only (a store
 * exception message can carry a path or a key). A real cancel is a shutdown and always ends the
 * loop; a cancellation that came from inside the purge while this coroutine is still active is
 * just a failed tick.
 */
internal class PurgeLoop(
    private val purge: suspend () -> Int,
    private val pause: Pause = Pause.REAL,
    private val log: (String) -> Unit = ::logWorkerLine,
) {
    suspend fun run(): Nothing {
        while (true) {
            purgeOnce()
            pause.pause(INTERVAL)
        }
    }

    private suspend fun purgeOnce() {
        try {
            purge()
        } catch (failure: Exception) {
            if (failure is CancellationException) {
                currentCoroutineContext().ensureActive()
            } else {
                log("purge failed (${failure::class.simpleName})")
            }
            // A missed tick; the next one tries again.
        }
    }

    companion object {
        /** How often finished rows are purged. Fixed: the operator has no setting for it. */
        val INTERVAL: Duration = Duration.ofSeconds(60)
    }
}
