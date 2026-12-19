package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.shared.api.TranscriptionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pulled server delete must win over an unsent local edit: after the applier applies the
 * delete, that id's queued SAVE (and resave mark) is dropped in the in-memory queue database
 * [InMemorySyncQueueDatabase] WITHOUT inserting a delete row, so the next drain cannot push
 * the save and resurrect the item. A live row with no server delete is untouched, a delete
 * with nothing queued is a no-op, and a delete whose stored_at cannot be parsed drops nothing.
 *
 * The queue here is the in-memory queue database (the same remove+clearResave+transaction
 * body as the production SqliteSyncQueueDatabase, minus the Android SQLite host), not a fake
 * probe: the test asserts the row is gone, no DELETE row appeared, and the resave mark was
 * cleared. The Android SQLite host needs Robolectric/instrumented (not on a plain JVM); the
 * removal logic is identical in both.
 */
class PullApplierDropsQueuedSaveOnDeleteTest {

    private val clientD = "00000003-0000-4000-8000-000000000003"
    private val clientB = "00000002-0000-4000-8000-000000000002"
    private val storedAt = "2023-11-14T22:13:20.000Z"
    private val createdAtMs = 1_700_000_000_000L

    private fun aRecord(
        clientId: String,
        deleted: Boolean = false,
        storedAt: String = this.storedAt,
    ): TranscriptionRecord =
        TranscriptionRecord(
            clientId = clientId,
            change = 1L,
            deleted = deleted,
            keyVersion = 0,
            encrypted = null,
            storedAt = storedAt,
        )

    private fun anOkResult(vararg records: TranscriptionRecord): PullRunResult =
        PullRunResult(PullOutcome.Ok(records.toList(), "next"), false)

    private fun aTranscription(clientId: String) =
        Transcription(clientId, "local words", TranscriptionSource.LOCAL, "small.en", 1200, createdAtMs)

    /** Queues an unsent SAVE for [clientId] with a pending-save marker and a resave mark. */
    private fun queuedSave(queue: InMemorySyncQueueDatabase, clientId: String) {
        queue.insertIfAbsent(clientId, "local words", "local", "small.en", 1200, createdAtMs, SyncQueueSql.KIND_SAVE)
        queue.markPendingSave(clientId, 1L)
        queue.markResave(clientId)
        assertTrue("android_sync: the save is queued", queue.queuedIds().contains(clientId))
    }

    @Test
    fun `a pulled delete drops the queued save in the in-memory queue database, no delete row`() {
        val sink = RecordingPullSink().apply { applyRemoteRow(aTranscription(clientD)) }
        val queue = InMemorySyncQueueDatabase().apply { queuedSave(this, clientD) }

        val report = PullApplier(sink, queue).apply(anOkResult(aRecord(clientD, deleted = true)))

        assertEquals("android_sync: the pulled delete counts deleted", 1, report.deleted)
        assertEquals("android_sync: the delete reached the sink", listOf(clientD), sink.deleteIds())
        assertFalse("android_sync: the queued SAVE is gone", queue.queuedIds().contains(clientD))
        assertFalse("android_sync: no DELETE row was inserted", queue.isDeleteQueued(clientD))
        assertFalse("android_sync: the resave mark is cleared", queue.takeResave(clientD))
        assertFalse("android_sync: the device does not hold the row", sink.holds(clientD))
    }

    @Test
    fun `a refused pulled delete drops the queued save too, delete wins`() {
        val sink = RecordingPullSink().apply {
            deleteAnswer = false
            applyRemoteRow(aTranscription(clientD))
        }
        val queue = InMemorySyncQueueDatabase().apply { queuedSave(this, clientD) }

        val report = PullApplier(sink, queue).apply(anOkResult(aRecord(clientD, deleted = true)))

        assertEquals("android_sync: a delete this device did not hold counts refusedDelete", 1, report.refusedDelete)
        assertFalse("android_sync: the queued SAVE is dropped even when the device did not hold the row", queue.queuedIds().contains(clientD))
        assertFalse("android_sync: no DELETE row was inserted", queue.isDeleteQueued(clientD))
        assertFalse("android_sync: the resave mark is cleared", queue.takeResave(clientD))
    }

    @Test
    fun `a live row with no server delete is not dropped`() {
        val sink = RecordingPullSink()
        val queue = InMemorySyncQueueDatabase().apply { queuedSave(this, clientB) }

        val report = PullApplier(sink, queue).apply(anOkResult(aRecord(clientB)))  // live, queued -> skipped

        assertEquals("android_sync: a queued live row is skipped", 1, report.skippedQueued)
        assertTrue("android_sync: the live queued SAVE remains queued", queue.queuedIds().contains(clientB))
        assertFalse("android_sync: no DELETE row appeared", queue.isDeleteQueued(clientB))
        assertTrue("android_sync: the device was not sent a delete", sink.deleteIds().isEmpty())
    }

    @Test
    fun `a delete with nothing queued is a no-op`() {
        val sink = RecordingPullSink().apply { deleteAnswer = false }
        val queue = InMemorySyncQueueDatabase()  // nothing queued for clientD

        val report = PullApplier(sink, queue).apply(anOkResult(aRecord(clientD, deleted = true)))

        assertEquals("android_sync: a delete for a row the device does not hold counts refusedDelete", 1, report.refusedDelete)
        assertFalse("android_sync: nothing became queued", queue.queuedIds().contains(clientD))
        assertFalse("android_sync: no DELETE row appeared", queue.isDeleteQueued(clientD))
    }

    @Test
    fun `a delete with an unreadable storedAt does not drop the queued save`() {
        val sink = RecordingPullSink()
        val queue = InMemorySyncQueueDatabase().apply { queuedSave(this, clientD) }

        val report = PullApplier(sink, queue).apply(anOkResult(aRecord(clientD, deleted = true, storedAt = "not-a-date")))

        assertEquals("android_sync: an unreadable stored_at counts unreadable", 1, report.unreadable)
        assertTrue("android_sync: the queued SAVE stays when the date cannot be parsed", queue.queuedIds().contains(clientD))
        assertFalse("android_sync: no DELETE row appeared", queue.isDeleteQueued(clientD))
        assertTrue("android_sync: the device was not sent a delete", sink.deleteIds().isEmpty())
    }

    @Test
    fun `the in-memory database drop removes the save and resave mark and inserts no delete row`() {
        val queue = InMemorySyncQueueDatabase().apply { queuedSave(this, clientD) }

        queue.dropQueuedSave(clientD)

        assertFalse("android_sync: the queued SAVE is gone", queue.queuedIds().contains(clientD))
        assertFalse("android_sync: no DELETE row was inserted", queue.isDeleteQueued(clientD))
        assertFalse("android_sync: the resave mark is cleared", queue.takeResave(clientD))
    }
}
