package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Service-level: a queued unsent SAVE for an id the server has since deleted is dropped by
 * the pull, so the next drain pushes nothing for that id and cannot resurrect it.
 *
 * The service is built with the in-memory queue database [InMemorySyncQueueDatabase] (the
 * queue probe the applier drops through), a [RecordingPullSink] holding the row, and a
 * scripted transport that serves one page with a delete for the id. The pull runs through
 * the service's own `pullTrigger` (the never-throwing seam the app calls), then a fresh
 * drain is run and must push nothing for the id.
 *
 * The delete item carries the shape the server sends for a delete: no key version and no body.
 */
class QueuedSyncServiceDropsQueuedSaveOnPullDeleteTest {

    private val x = "00000003-0000-4000-8000-000000000003"
    private val storedAt = "2023-11-14T22:13:20.000Z"
    private val createdAtMs = 1_700_000_000_000L

    private fun trans(id: String) =
        Transcription(id, "local words", TranscriptionSource.LOCAL, "small.en", 1200, createdAtMs)

    private fun deletedItem(id: String) =
        """{"client_id":"$id","change":1,"deleted":true,"stored_at":"$storedAt"}"""

    private fun page(items: List<String>, next: String) =
        """{"items":[${items.joinToString(",")}],"next":"$next","more":false}"""

    @Test
    fun `a pulled delete drops the queued save and the next drain pushes nothing`() {
        val database = InMemorySyncQueueDatabase()
        val uploader = ScriptedUploader()
        val sink = RecordingPullSink()
        sink.applyRemoteRow(trans(x))  // the device already holds the row, so the delete has something to remove

        val transport = ScriptedPullTransport(
            listOf(
                PullTransportResult.Answered(200, page(listOf(deletedItem(x)), "n1")),
                PullTransportResult.Answered(200, page(emptyList(), "n1")),
            ),
        )
        val subject = QueuedSyncService(
            database = database,
            uploader = uploader,
            probe = ScriptedProbe(true),
            pullTransport = transport,
            pullSink = sink,
            recordKeys = null,
        )

        subject.enqueue(trans(x))  // an unsent local SAVE
        assertTrue("android_sync: the save is queued before the pull", database.queuedIds().contains(x))

        subject.pullTrigger?.run()  // the pull applies the delete and drops the queued SAVE

        assertFalse("android_sync: the queued SAVE is dropped after the pull", database.queuedIds().contains(x))
        assertEquals("android_sync: the delete reached the sink", listOf(x), sink.deleteIds())
        assertFalse("android_sync: the device does not hold the row", sink.holds(x))

        // the next drain must not push the save (it is gone) and must not resurrect it
        subject.pushPending()
        val pushed = uploader.received.map { it.clientId }
        assertFalse("android_sync: the next drain pushes nothing for the deleted id", x in pushed)
        assertEquals("android_sync: nothing was uploaded at all", emptyList<String>(), pushed)
    }
}
