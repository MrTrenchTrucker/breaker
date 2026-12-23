package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Whose takes wait in the sync queue: one plain file beside the owner file, holding the account id and the username
 * of a session. The id alone does not name a person, because every server counts its accounts from one. The
 * username counts with ASCII case folded, as the server compares it.
 *
 * Writes go to a temporary file beside the target and are renamed over it in one atomic step. The content is never
 * logged and never put in a message.
 */
internal class QueueNameplate(private val file: File) {

    /** What the nameplate says about a session. */
    enum class Answer {
        /** No nameplate: nobody is named. */
        ABSENT,

        /** The nameplate names the account id and the username of the session. */
        SAME,

        /** The nameplate names another person, or it cannot be read. */
        OTHER,
    }

    /** Compares the nameplate with [session]. */
    fun compare(session: AuthSession): Answer {
        if (!file.exists()) return Answer.ABSENT
        val expected = contentFor(session)
        val same = try {
            file.length() == expected.size.toLong() && file.readBytes().contentEquals(expected)
        } catch (e: IOException) {
            false
        }
        return if (same) Answer.SAME else Answer.OTHER
    }

    /** Names the person of [session], atomically. */
    fun write(session: AuthSession) {
        val folder: File = file.absoluteFile.parentFile ?: throw IOException("no folder")
        Files.createDirectories(folder.toPath())
        val temp = File(folder, file.name + TEMP_SUFFIX)
        try {
            Files.write(temp.toPath(), contentFor(session))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            discard(temp)
            throw e
        }
    }

    /** Takes the name away; safe to call when there is none. Throws when the file stays. */
    fun remove() {
        if (!file.delete() && file.exists()) throw IOException("could not delete " + file.name)
    }

    private fun contentFor(session: AuthSession): ByteArray =
        "${session.accountId}\n${folded(session.username)}".toByteArray(StandardCharsets.UTF_8)

    /** [name] with A to Z in lower case and every other character as it is. */
    private fun folded(name: String): String =
        name.map { if (it in 'A'..'Z') it + ('a' - 'A') else it }.joinToString("")

    /** Drops a leftover temporary file; safe to call when there is none. */
    private fun discard(temp: File) {
        try {
            Files.deleteIfExists(temp.toPath())
        } catch (e: IOException) {
            // A leftover temporary file is overwritten by the next write.
        }
    }

    companion object {
        /** The file name, in the directory of the owner file. */
        const val FILE_NAME: String = "queue-nameplate"
        private const val TEMP_SUFFIX: String = ".tmp"
    }
}

/**
 * Keeps the sync queue with the person it belongs to. It is asked before anything is put back in the queue and before
 * anything is sent. The account-change guard compares account ids; this also tells apart two people who have the same
 * id on two servers. [clearForAnother] empties the queue and forgets the pull cursor.
 */
internal class QueueHolder(
    private val nameplate: QueueNameplate,
    private val clearForAnother: () -> Unit,
) {
    /**
     * True when the queue belongs to the person of [session]. A queue without a nameplate gets one and keeps its rows.
     * The queue of another person is cleared first and named after that. False when a clear or a write failed: then
     * nothing may be sent, and the next call tries again. Never throws.
     */
    fun belongsTo(session: AuthSession): Boolean =
        try {
            val answer = nameplate.compare(session)
            if (answer == QueueNameplate.Answer.OTHER) clearForAnother()
            if (answer != QueueNameplate.Answer.SAME) nameplate.write(session)
            true
        } catch (e: Exception) {
            false
        }

    /** Names the person of [session] when nobody is named; a nameplate on file stays as it is. For the sign-out. */
    fun nameWhenAbsent(session: AuthSession) {
        if (nameplate.compare(session) == QueueNameplate.Answer.ABSENT) nameplate.write(session)
    }
}

/**
 * Empties the queue with [clearQueue], then takes the nameplate in [filesDir] away, because an empty queue belongs to
 * nobody. With the name of the last person on it the first check of the next person clears a second time, and a take
 * saved before that check goes with it. A clear that throws leaves the name on the rows.
 */
internal fun clearQueueAndName(filesDir: File, clearQueue: () -> Unit) {
    clearQueue()
    QueueNameplate(File(filesDir, QueueNameplate.FILE_NAME)).remove()
}

/** Builds the holder over the nameplate in [filesDir], the directory of the owner file. */
internal fun queueHolder(filesDir: File, clearForAnother: () -> Unit): QueueHolder =
    QueueHolder(QueueNameplate(File(filesDir, QueueNameplate.FILE_NAME)), clearForAnother)
