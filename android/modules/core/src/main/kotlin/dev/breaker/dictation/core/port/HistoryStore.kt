package dev.breaker.dictation.core.port

import dev.breaker.dictation.core.model.Transcription

/**
 * Keeps transcriptions so they can be re-read, re-copied and pushed later.
 *
 * Implemented by the history module against the phone's own database. Every
 * transcription is saved whatever produced it — local or server — so switching
 * engines never makes a dictation disappear.
 */
interface HistoryStore {
    /** Save [transcription], replacing any existing row with the same id. */
    fun save(transcription: Transcription)

    /**
     * Saves like [save] and returns true when the save also cleared the user's
     * own delete mark of that id (the id was deleted on this phone and is now
     * saved again); the default reports false.
     */
    fun saveReportingResave(transcription: Transcription): Boolean {
        save(transcription)
        return false
    }

    /** The [limit] most recent transcriptions, newest first. */
    fun list(limit: Int): List<Transcription>

    /** Delete one transcription. Returns true when a row was removed. */
    fun delete(id: String): Boolean

    /**
     * Calls [listener] after a change to the stored rows that came from the sync pull rather
     * than from this app's own save or delete: a pulled row is stored, or a delete made on
     * another device removes one. The default reports no change.
     */
    fun addChangeListener(listener: HistoryChangeListener) {}

    /** Stops calling [listener]. The default does nothing. */
    fun removeChangeListener(listener: HistoryChangeListener) {}
}

/** Told when the stored rows change under a reader. */
fun interface HistoryChangeListener {
    /** Called on the thread that applied the change, after the change can be read back from the store. */
    fun onHistoryChanged()
}
