package dev.breaker.dictation.sync

import dev.breaker.dictation.core.port.RecordKeys

/**
 * Saves the waiting copies before a password change and counts those that can never be saved; null stops the
 * change; see [PendingConversion.convertAll].
 *
 * No drain lock and no [SyncRunScope]: the caller holds the auth lock and a running drain may wait for it.
 * The copies go to the given [uploader], never to the one of this service, which may send only inside a
 * run. A new object shares no state with the drain, and the server answers a second push of one id and
 * version with no change. Works with sync off.
 */
fun QueuedSyncService.convertWaitingCopies(
    transport: PendingSealedTransport,
    keys: RecordKeys,
    uploader: SyncUploader,
): Int? = PendingConversion(transport, database, uploader, keys).convertAll()
