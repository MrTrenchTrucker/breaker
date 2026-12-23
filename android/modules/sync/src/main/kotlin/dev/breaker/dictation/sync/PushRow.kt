package dev.breaker.dictation.sync

import dev.breaker.dictation.core.port.RecordKeys

/** What sending one push row gave: the uploader's answer, or how the drain has to go on. */
internal sealed class PushRowResult {
    /** The uploader answered [outcome]; [retryAfterSeconds] is set only for a 429. */
    class Done(val outcome: UploadOutcome, val retryAfterSeconds: Int?) : PushRowResult()

    /** The server refused the row for good; the row is parked and the drain goes on. */
    object Parked : PushRowResult()

    /** The row cannot be pushed; nothing is sent, the drain goes on. */
    object Skipped : PushRowResult()

    /** The port holds no keys (version below 1, or it could not seal). */
    object NoKeys : PushRowResult()
}

/**
 * The push side of the drain: it builds the push of one queued row, sealed by the port, and sends
 * it. With no port at all nothing is sent and the row waits for a port, exactly as it does when a
 * port holds no keys. It touches the queue only to park a row the server refused for good.
 * Like the drain, it runs only while the drain lock is held, so it needs no lock of its own.
 */
internal class PushRow(
    private val database: SyncQueueDatabase,
    private val uploader: SyncUploader,
    private val recordKeys: RecordKeys?,
) {
    /**
     * Builds the push of [entry], sealed by the port, and sends it. With no port there is no way to
     * seal, so the row is not sent and the drain stops: a queue that cannot be sealed sends nothing
     * rather than the text in plain. An exception thrown by the port propagates; one thrown by the
     * uploader is [UploadOutcome.FAILED].
     */
    fun send(entry: QueueEntry): PushRowResult {
        val keys = recordKeys
        if (keys == null) {
            return PushRowResult.NoKeys
        }
        val version = keys.currentKeyVersion()
        if (version < 1) {
            return PushRowResult.NoKeys
        }
        val push = when (val built = buildPortPush(keys, entry)) {
            is PortPush.Ready -> built.push
            PortPush.Skip -> null
            PortPush.NoKeys -> return PushRowResult.NoKeys
        }
        if (push == null) {
            return PushRowResult.Skipped
        }
        // The resave mark rides this first push attempt and is consumed here; only a 409 puts it back.
        val marked = database.takeResave(entry.clientId)
        return try {
            PushRowResult.Done(uploader.upload(if (marked) push.copy(resave = true) else push), null)
        } catch (e: PermanentRefusalException) {
            val conflict = e.status == PermanentRefusalException.CONFLICT_409
            if (conflict || PermanentRefusalException.isPermanentRefusal(e.status)) {
                // A permanent refusal about this row (400, 413) or a 409 conflict: park it and keep its reason.
                val reason = if (conflict) keyConflictReason(e.reason, push.keyVersion) else e.reason
                database.transaction {
                    val parked = database.parkRow(entry.clientId, PermanentRefusalException.capReason(reason))
                    // A 409 row can be sent again at a newer key version. For an id the server holds as
                    // deleted, a push without the mark is answered as done and not stored, so the mark
                    // stays. A delete queued during this push wins and gets no mark.
                    if (conflict && marked && parked && !database.isDeleteQueued(entry.clientId)) {
                        database.markResave(entry.clientId)
                    }
                }
                PushRowResult.Parked
            } else {
                // A refusal about this row that is not permanent (401, 403, 429, 503, ...):
                // nothing parked, the drain stops. Only a 429 carries its Retry-After seconds.
                val wait =
                    if (e.status == PermanentRefusalException.RATE_LIMITED_429) e.retryAfterSeconds else null
                PushRowResult.Done(UploadOutcome.FAILED, wait)
            }
        } catch (e: Exception) {
            PushRowResult.Done(UploadOutcome.FAILED, null)
        }
    }
}
