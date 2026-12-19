package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.PullSink
import kotlin.collections.ArrayList
import kotlin.collections.HashSet

/**
 * A recording PullSink: every call remembered in order, answers set by the test, and the rows it
 * holds tracked so a test can assert a row is still on the "device" after a pull. One fake, stateful.
 */
internal class RecordingPullSink : PullSink {

    data class DeleteCall(val id: String, val deletedAt: Long)
    data class RowCall(val row: Transcription)

    val deletes = ArrayList<DeleteCall>()
    val rows = ArrayList<RowCall>()

    /** Rows the fake device currently holds, in insertion order. */
    private val held = LinkedHashMap<String, Transcription>()

    var rowAnswer = true
    var deleteAnswer = true
    var throwOn: Throwable? = null

    override fun applyRemoteDelete(id: String, deletedAt: Long): Boolean {
        throwOn?.let { throw it }
        deletes.add(DeleteCall(id, deletedAt))
        held.remove(id)
        return deleteAnswer
    }

    override fun applyRemoteRow(row: Transcription): Boolean {
        throwOn?.let { throw it }
        rows.add(RowCall(row))
        held[row.id] = row
        return rowAnswer
    }

    fun rowIds(): List<String> = rows.map { it.row.id }
    fun deleteIds(): List<String> = deletes.map { it.id }
    fun deleteCalls(): List<String> = deletes.map { "${it.id}@${it.deletedAt}" }

    /** True when the fake device currently holds a row with this id. */
    fun holds(id: String): Boolean = held.containsKey(id)

    /** The ids the fake device currently holds. */
    fun heldIds(): Set<String> = held.keys.toSet()
}

/** A recording QueueProbe: a set of queued ids, an ordered queuedIds list, a call counter. */
internal class RecordingQueueProbe : QueueProbe {

    val queued = HashSet<String>()
    var queuedIdsList: List<String> = emptyList()
    var isQueuedCalls = 0
    var queuedIdsCalls = 0

    override fun isQueued(clientId: String): Boolean {
        isQueuedCalls++
        return clientId in queued
    }

    override fun queuedIds(): List<String> {
        queuedIdsCalls++
        return queuedIdsList
    }

    override fun dropQueuedSave(clientId: String) {
        queued.remove(clientId)
    }
}
