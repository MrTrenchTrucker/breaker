package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.tokens.TokenStore
import java.time.Duration
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal val SESSION_PURGE_INTERVAL: Duration = Duration.ofHours(24)

private val logger: Logger = Logger.getLogger("dev.breaker.server.syncapi.sessionpurge")

/**
 * Deletes dead session rows: one sweep at once (the boot sweep), then one every [interval],
 * until the coroutine is cancelled. A failure of one sweep is swallowed and the next tick tries
 * again; it is logged at WARN with the exception class name only (never the message - a store
 * failure can carry a path or a key). A cancellation is never swallowed. [pause] is the seam for
 * a test: it waits for [interval], and a test passes a recording pause so no test waits a real
 * day.
 */
internal suspend fun runSessionPurgeSweep(
    store: TokenStore,
    interval: Duration = SESSION_PURGE_INTERVAL,
    pause: suspend (Duration) -> Unit = { delay(it.toMillis()) },
) {
    while (true) {
        try {
            store.purgeDeadSessions()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            // Class name only: a store failure message can carry a path or a key.
            val name = failure::class.simpleName ?: "Exception"
            logger.warning("session purge: $name")
        }
        pause(interval)
    }
}
