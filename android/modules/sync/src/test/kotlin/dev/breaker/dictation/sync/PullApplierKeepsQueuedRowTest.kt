package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.shared.api.TranscriptionRecord
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F7 control: a queued id survives a full list that omits it. GREEN on the base SHA
 * (the prune already keeps queued ids) and green after - this is the proof that T1 is
 * not testing the queued path.
 *
 * The assertion is on what the fake device holds, not on a deleted port method's
 * recording, so it compiles and means something after the prune is gone.
 */
class PullApplierKeepsQueuedRowTest {

    private val queued = "00000009-0000-4000-8000-000000000009"
    private val listed = "00000001-0000-4000-8000-000000000001"

    private fun aRecord(clientId: String): TranscriptionRecord =
        TranscriptionRecord(
            clientId = clientId,
            change = 1L,
            deleted = false,
            keyVersion = 0,
            encrypted = null,
            storedAt = "2023-11-14T22:13:20.000Z",
        )

    private fun aHeldRow(clientId: String): Transcription =
        Transcription(
            id = clientId,
            text = "already on the device",
            source = TranscriptionSource.LOCAL,
            model = "test-model",
            durationMs = 0L,
            createdAt = 0L,
        )

    @Test
    fun `a full list omitting a queued id keeps the queued row`() {
        val sink = RecordingPullSink()
        val probe = RecordingQueueProbe()
        // The queued row is already on the fake device, and it waits in the push queue.
        sink.applyRemoteRow(aHeldRow(queued))
        probe.queuedIdsList = listOf(queued)
        // A full list carrying only `listed`; `queued` is absent from the list.
        val result = PullRunResult(PullOutcome.Ok(listOf(aRecord(listed)), "next"), fullList = true)

        PullApplier(sink, probe).apply(result)

        // At the base SHA the prune's keep set includes every queued id, so `queued`
        // survives; with the prune gone, nothing prunes and it survives too. Green both ways.
        assertTrue("a queued id survives a full list that omits it", sink.holds(queued))
    }
}