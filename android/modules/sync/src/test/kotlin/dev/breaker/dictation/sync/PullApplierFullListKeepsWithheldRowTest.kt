package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.shared.api.TranscriptionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F7 red-first control: a finished full list that leaves a row out must not delete it,
 * and a delete record still deletes. T1 is the behaviour under test; T2 is the control
 * that stops T1 from being satisfied by a pull that does nothing at all.
 *
 * RecordingPullSink holds the rows it is given, so "the row survives" is observed
 * directly on what the fake device holds - not on what a deleted port method was asked.
 */
class PullApplierFullListKeepsWithheldRowTest {

    private val withheld = "00000007-0000-4000-8000-000000000007"
    private val listed = "00000001-0000-4000-8000-000000000001"
    private val listedB = "00000002-0000-4000-8000-000000000002"

    private fun aRecord(clientId: String, deleted: Boolean = false): TranscriptionRecord =
        TranscriptionRecord(
            clientId = clientId,
            change = 1L,
            deleted = deleted,
            keyVersion = 0,
            encrypted = null,
            storedAt = "2023-11-14T22:13:20.000Z",
        )

    private fun aHeldRow(clientId: String): Transcription =
        Transcription(
            id = clientId,
            text = "already on the device",
            source = TranscriptionSource.SERVER,
            model = "test-model",
            durationMs = 0L,
            createdAt = 0L,
        )

    /** T1: a full list that withholds a row must not delete it. RED at the base SHA. */
    @Test
    fun `a finished full list does not delete a row the server withholds`() {
        val sink = RecordingPullSink()
        val probe = RecordingQueueProbe()
        // The withheld row is already on the fake device.
        sink.applyRemoteRow(aHeldRow(withheld))
        // A full list carrying A and B; `withheld` is absent and unqueued.
        val result = PullRunResult(
            PullOutcome.Ok(listOf(aRecord(listed), aRecord(listedB)), "next"),
            fullList = true,
        )

        PullApplier(sink, probe).apply(result)

        // At the base SHA the prune runs with a keep set that omits `withheld`, so the
        // fake drops it from held; with the prune gone, nothing prunes and it survives.
        assertTrue("the withheld row is still on the fake device", sink.holds(withheld))
    }

    /** T2 (control): a delete record still deletes. GREEN before and after. */
    @Test
    fun `a full list carrying a delete record still deletes that row`() {
        val sink = RecordingPullSink()
        val probe = RecordingQueueProbe()
        val result = PullRunResult(
            PullOutcome.Ok(listOf(aRecord(withheld, deleted = true)), "next"),
            fullList = true,
        )

        PullApplier(sink, probe).apply(result)

        assertEquals(
            "android_sync: the delete record deletes the row",
            listOf(withheld),
            sink.deleteIds(),
        )
    }
}