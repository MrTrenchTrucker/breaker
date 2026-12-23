package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.port.SyncService

/**
 * Builds the sync worker and routes its parked-row reports into [attention].
 * The holder is passed in so the app owns one instance. [redrawHome] runs after each report, on the drain's
 * thread, because Home names the takes the server refused.
 */
internal fun buildSyncWorker(
    service: SyncService,
    background: Background,
    scheduler: SyncScheduler,
    sessionGate: () -> AuthSession?,
    pendingCount: () -> Int,
    attention: SyncAttention,
    redrawHome: () -> Unit = {},
): SyncWorker = SyncWorker(
    service = service,
    background = background,
    scheduler = scheduler,
    sessionGate = sessionGate,
    pendingCount = pendingCount,
    onParked = {
        attention.record(it)
        redrawHome()
    },
)
