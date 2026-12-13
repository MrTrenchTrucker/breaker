package dev.breaker.dictation.sync

import dev.breaker.shared.api.TranscriptionRecord
import dev.breaker.shared.api.sync.SyncBody
import dev.breaker.shared.api.sync.SyncBodyCodec
import dev.breaker.shared.api.sync.SyncSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The seal binds the record's own id. The client id of a row is the id of that one record (the
 * account is a separate column on the server), and [AesRecordKeys] seals and opens with the
 * production associated data: the client id, a newline, the key version. So a body sealed for one
 * record cannot be opened under another record's id, on the way in or on the way out.
 */
class RecordIdBindingTest {

    private val clientA = "00000001-0000-4000-8000-000000000001"
    private val clientB = "00000001-0000-4000-8000-000000000002"
    private val keys = AesRecordKeys()
    private val sink = RecordingPullSink()
    private val probe = RecordingQueueProbe()

    private fun frameOfA(): String {
        val body = SyncBody("words of record A", SyncSource.LOCAL, "small.en", 1_200, 1_700_000_000_000L)
        return keys.seal(clientA, SyncBodyCodec.encodeBody(body)).encrypted
    }

    private fun record(clientId: String, encrypted: String): TranscriptionRecord =
        TranscriptionRecord(
            clientId = clientId,
            change = 1L,
            deleted = false,
            keyVersion = 1,
            encrypted = encrypted,
            storedAt = "2023-11-14T22:13:20.000Z",
        )

    private fun apply(record: TranscriptionRecord): ApplyReport =
        PullApplier(sink, probe, keys).apply(PullRunResult(PullOutcome.Ok(listOf(record), "next"), false))

    /** A failure here means a server can serve one record's sealed body under another record's id and the phone shows it. */
    @Test
    fun `a body sealed for one record and served under another record id is unreadable and never stored`() {
        val report = apply(record(clientB, frameOfA()))

        assertEquals("android_sync: the swapped row is unreadable", 1, report.unreadable)
        assertEquals("android_sync: nothing is stored", 0, report.stored)
        assertEquals("android_sync: the sink is never called", emptyList<String>(), sink.rowIds())
    }

    /** A failure here means the swap test above cannot fail: the record's own frame must open under its own id. */
    @Test
    fun `the same frame under its own record id opens and is stored`() {
        val report = apply(record(clientA, frameOfA()))

        assertEquals("android_sync: the row is stored", 1, report.stored)
        assertEquals("android_sync: nothing unreadable", 0, report.unreadable)
        assertEquals("android_sync: the stored id is the record's own", listOf(clientA), sink.rowIds())
    }

    /** A failure here means a push is sealed or sent under an id other than the queued row's. */
    @Test
    fun `a push is sealed for the queued row id and carries that id on the wire`() {
        val rig = ServiceRig()
        rig.queue(clientA)

        rig.push()

        val push = rig.uploader.received.single()
        val port = rig.keys!!
        assertEquals("android_sync: the wire client id is the row's", clientA, push.clientId)
        assertNotNull(
            "android_sync: the frame opens under the row's id",
            port.open(clientA, push.keyVersion, push.encrypted),
        )
        assertNull(
            "android_sync: the frame does not open under another id",
            port.open(clientB, push.keyVersion, push.encrypted),
        )
    }
}
