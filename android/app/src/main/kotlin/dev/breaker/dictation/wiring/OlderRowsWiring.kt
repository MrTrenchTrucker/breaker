package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.port.OlderHistory
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.core.port.SyncService
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.JdkHttpTransport
import dev.breaker.dictation.sync.OlderHistorySyncAdapter
import dev.breaker.dictation.sync.OlderPullTransport

/**
 * Builds the app's older-rows adapter: [OlderHistory] over [OlderRowsTransport], which speaks
 * `GET /v1/transcriptions/older` over JdkHttpTransport to the effective server address, with the
 * user's token from one addressed session per call.
 *
 * It lives in its own file so BreakerApp.kt can wire older rows without ever naming OlderRowsTransport
 * (the older-rows gate test pins that BreakerApp.kt and BreakerCompositionRoot.kt do not name it).
 *
 * The limits mirror the sync uploader's (CallLimits has no defaults): connect 10_000 ms and read
 * 30_000 ms as SyncHttpUploader uses, and a 5_242_880 byte reply cap for an older-rows page.
 *
 * The address comes from [serverUrl], read on every request, and the token from [addressedSession];
 * neither is kept. It answers null unless [syncOn] (release builds: sync is not allowed, so no
 * older read and no button). [offered] is true only when an addressed session exists, so available() is true exactly
 * when sync is allowed and a session exists.
 *
 * [recordKeys] opens a row stored at key_version 1 or higher; with none such a row is left out and
 * counted. The app hands the same port the sync queue gets (null unless sync is on).
 *
 * [deleteRow] enqueues a delete through [syncService] and asks [worker] to drain; it answers true
 * only when both ran, false on any exception or missing service/worker.
 *
 * [onRefused] is told the session of a call answered with 401.
 */
internal fun olderRowsTransport(
    syncOn: Boolean,
    serverUrl: () -> String,
    addressedSession: () -> AddressedSession?,
    syncService: SyncService,
    worker: dev.breaker.dictation.wiring.SyncWorker,
    transport: HttpTransport? = null,
    recordKeys: RecordKeys? = null,
    onRefused: (AddressedSession) -> Unit = {},
): OlderHistory? =
    if (!syncOn) null else OlderHistorySyncAdapter(
        transport = OlderRowsTransport(
            transport = transport ?: JdkHttpTransport(serverUrl),
            limits = CallLimits(10_000, 30_000, 5_242_880L),
            addressedSession = addressedSession,
            onRefused = onRefused,
        ),
        recordKeys = recordKeys,
        deleteRow = { id ->
            syncService.enqueueDelete(id)
            worker.onSave()
            true
        },
        offered = { addressedSession() != null },
    )
