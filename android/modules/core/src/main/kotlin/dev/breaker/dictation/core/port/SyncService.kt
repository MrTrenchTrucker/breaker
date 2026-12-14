package dev.breaker.dictation.core.port

import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.Transcription

/**
 * Pushes transcriptions to the Local Server.
 *
 * Implemented by the sync module. Every transcription is pushed when the
 * server is reachable — including the ones the phone transcribed on its own —
 * and the push is idempotent: a retry after a failure never leaves a duplicate
 * on the server.
 */
interface SyncService {
    /**
     * Push everything still pending and report what left the phone. Safe to
     * call when the server is unreachable: the queue stays pending.
     */
    fun pushPending(): SyncReport

    /** Queue [transcription] for the next push. */
    fun enqueue(transcription: Transcription)

    /** Queue [transcription] for the next push, marking it as a re-save: the phone deleted this
     *  id itself and is saving it again, so the push must carry the resave flag and let the server
     *  re-accept it. The mark rides the first push attempt only and is consumed there. The default
     *  delegates to the single-argument call, so an implementer that does not override this carries
     *  no resave flag. */
    fun enqueue(transcription: Transcription, resaveAfterLocalDelete: Boolean) {
        enqueue(transcription)
    }

    /** Queue the deletion of the transcription [clientId] for the next push.
     *
     * Removes any queued row of that id (parked or not) first, then inserts the delete row at the
     * tail: the delete always wins, so a save of the same id that is still queued is removed first
     * and the delete entry is sent even if the save was never pushed. Idempotent in count, not in
     * place: a second enqueueDelete keeps one delete row but moves it to the tail.
     */
    fun enqueueDelete(clientId: String)
}
