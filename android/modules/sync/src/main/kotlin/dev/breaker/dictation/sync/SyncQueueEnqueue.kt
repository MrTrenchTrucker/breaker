package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.shared.api.sync.SyncSource

/**
 * The queue-write body of [QueuedSyncService], kept out of that file so it stays within the
 * module's line cap, the same way [RecordKeyPush] is kept out.
 *
 * Queues [transcription] as one row and, when [resaveAfterLocalDelete] is true, writes the resave
 * mark for the same id — both inside this one transaction, so the row and the mark commit together.
 *
 * A parked row with this id is unparked and replaced keeping its seq, so it re-enters the normal
 * drain. A live (not parked) row keeps its first copy. A queued delete of this id is replaced by the
 * save. The parked-row resave path does not set the mark; only [resaveAfterLocalDelete] does, and
 * that mark rides the first push attempt only — the drain consumes it there.
 */
internal fun enqueueRow(
    database: SyncQueueDatabase,
    transcription: Transcription,
    resaveAfterLocalDelete: Boolean,
) {
    val source = when (transcription.source) {
        TranscriptionSource.LOCAL -> SyncSource.LOCAL.wire
        TranscriptionSource.SERVER -> SyncSource.SERVER.wire
    }
    database.transaction {
        // Resave rule: a parked row with this id is unparked and replaced in one atomic step,
        // keeping its seq; a live row keeps its first copy and a queued delete is replaced.
        val parked = database.parkedReason(transcription.id)
        if (parked != null) {
            database.resaveRow(
                clientId = transcription.id, text = transcription.text, source = source,
                model = transcription.model, durationMs = transcription.durationMs,
                createdAtMs = transcription.createdAt,
            )
        } else if (!database.replaceQueuedDeleteWithSave(clientId = transcription.id, text = transcription.text, source = source, model = transcription.model, durationMs = transcription.durationMs, createdAtMs = transcription.createdAt)) {
            database.insertIfAbsent(
                clientId = transcription.id, text = transcription.text, source = source,
                model = transcription.model, durationMs = transcription.durationMs,
                createdAtMs = transcription.createdAt, kind = SyncQueueSql.KIND_SAVE,
            )
        }
        if (resaveAfterLocalDelete) database.markResave(transcription.id)
    }
}