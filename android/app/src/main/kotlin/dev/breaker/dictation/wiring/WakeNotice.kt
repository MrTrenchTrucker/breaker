package dev.breaker.dictation.wiring

import dev.breaker.dictation.host.RefusalHold
import java.io.File

/** The notice file: written when the guard fires, read at start, deleted when the launcher takes it for display. */
internal object WakeNotice {
    /** The notice waiting on disk, or null when none waits. */
    fun pending(dir: File): String? = try {
        File(dir, WAKE_NOTICE_PENDING).takeIf { it.exists() }?.readText(Charsets.UTF_8)?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null
    }

    /** Deletes the waiting notice once the launcher has taken [sentence] for display. Any other sentence leaves the file alone. */
    fun shown(sentence: String, dir: File) {
        if (sentence == WAKE_GUARD_NOTICE) File(dir, WAKE_NOTICE_PENDING).delete()
    }

    /** Holds the waiting notice for the launcher; the file goes when the launcher takes the sentence. */
    fun restore(dir: File, hold: RefusalHold) {
        val sentence = pending(dir) ?: return
        hold.set(sentence) { shown(sentence, dir) }
    }
}
