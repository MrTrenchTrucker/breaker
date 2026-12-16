package dev.breaker.dictation.training.client

import dev.breaker.dictation.core.model.PhraseKind
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The guided recording over a scripted audio source and a real store folder: the 10 to 20 rule, what a take that is
 * not kept leaves behind, cancel, and every state after each answer. Typed answers only, no word. Not compiled or
 * run yet.
 */
class GuidedRecordingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val source = ScriptedAudioSource()

    private fun fixture(wake: Int = 10, send: Int = 10) = TrainingFixture(folder.root, wake, send)

    private fun guided(fx: TrainingFixture) = GuidedRecording(PhraseRecorder(source), fx.store)

    /** One take of [kind] with [total] samples of [value]; answers what finish said. */
    private fun take(g: GuidedRecording, kind: PhraseKind, total: Int = RecorderBounds.MIN_SAMPLES, value: Float = 0.5f): FinishResult {
        assertEquals("training-client: the take did not start", BeginResult.STARTED, g.begin(kind))
        source.deliverSamples(total, value)
        return g.finish()
    }

    @Test
    fun `a usable take is stored under its kind and the count goes up by one`() {
        val fx = fixture()
        val g = guided(fx)
        val result = take(g, PhraseKind.SEND)
        val kept = result as FinishResult.Kept
        assertEquals("training-client: the kind of the kept take changed", PhraseKind.SEND, kept.kind)
        assertEquals("training-client: the count after a kept take is not one more", 11, kept.progress.have)
        assertEquals("training-client: the wake phrase count moved", 10, g.progress(PhraseKind.WAKE).have)
        assertTrue("training-client: the new id is not on disk for send", kept.id in g.storedIds(PhraseKind.SEND))
        val bytes = (fx.store.read(PhraseKind.SEND, kept.id) as StoreResult.Ok).value
        assertArrayEquals("training-client: the stored sample is not the take", fx.encoder.expected(FloatArray(RecorderBounds.MIN_SAMPLES) { 0.5f }), bytes)
        assertNull("training-client: a finished take is still recording", g.recordingKind)
    }

    @Test
    fun `the twentieth sample is kept and a twenty first is never started`() {
        val fx = fixture(wake = 19)
        val g = guided(fx)
        val kept = take(g, PhraseKind.WAKE) as FinishResult.Kept
        assertEquals("training-client: the twentieth sample was not kept", 20, kept.progress.have)
        assertTrue("training-client: twenty is not at the limit", kept.progress.atLimit)
        val starts = source.startCalls
        assertEquals("training-client: a 21st take was started", BeginResult.AT_LIMIT, g.begin(PhraseKind.WAKE))
        assertEquals("training-client: a 21st take reached the source", starts, source.startCalls)
        assertNull("training-client: a refused begin left a recording", g.recordingKind)
        assertFalse("training-client: nineteen is at the limit", KindProgress(PhraseKind.WAKE, 19).atLimit)
    }

    @Test
    fun `ids the server confirmed count toward the limit`() {
        val fx = fixture(wake = 15)
        val g = guided(fx)
        for (n in 1..5) assertTrue(fx.store.markConfirmed(PhraseKind.WAKE, "c$n") is StoreResult.Ok)
        assertEquals("training-client: confirmed ids were not counted", 20, g.progress(PhraseKind.WAKE).have)
        assertEquals("training-client: a begin past the limit with confirmed ids", BeginResult.AT_LIMIT, g.begin(PhraseKind.WAKE))
        assertEquals("training-client: the send count moved", 10, g.progress(PhraseKind.SEND).have)
    }

    @Test
    fun `an id that is both stored and confirmed is counted once`() {
        val fx = fixture(wake = 12)
        val g = guided(fx)
        assertTrue(fx.store.markConfirmed(PhraseKind.WAKE, "w1") is StoreResult.Ok)
        assertEquals("training-client: a stored and confirmed id was counted twice", 12, g.progress(PhraseKind.WAKE).have)
    }

    @Test
    fun `training is offered at ten samples of each phrase and not at nine`() {
        val nineWake = guided(fixture(wake = 9, send = 10))
        assertFalse("training-client: nine wake samples can train", nineWake.progress(PhraseKind.WAKE).canTrain)
        assertFalse("training-client: nine wake samples are ready to train", nineWake.readyToTrain())
        assertTrue("training-client: ten send samples cannot train", nineWake.progress(PhraseKind.SEND).canTrain)
    }

    @Test
    fun `one phrase short keeps the whole flow not ready until it has ten`() {
        val fx = fixture(wake = 10, send = 9)
        val g = guided(fx)
        assertFalse("training-client: ready with nine send samples", g.readyToTrain())
        take(g, PhraseKind.SEND)
        assertTrue("training-client: not ready with ten of each", g.readyToTrain())
    }

    @Test
    fun `the suggested count is fifteen`() {
        assertFalse("training-client: 14 reached the default", KindProgress(PhraseKind.WAKE, 14).reachedDefault)
        assertTrue("training-client: 15 did not reach the default", KindProgress(PhraseKind.WAKE, 15).reachedDefault)
        assertFalse("training-client: 9 can train", KindProgress(PhraseKind.WAKE, 9).canTrain)
        assertTrue("training-client: 10 cannot train", KindProgress(PhraseKind.WAKE, 10).canTrain)
    }

    @Test
    fun `a take that is not kept stores nothing and says why`() {
        val fx = fixture()
        val g = guided(fx)
        val before = g.storedIds(PhraseKind.WAKE)
        val encoded = fx.encoder.calls
        val cases = listOf(
            Triple(RecorderBounds.MIN_SAMPLES - 1, 0.5f, RejectReason.TOO_SHORT),
            Triple(RecorderBounds.MAX_SAMPLES + 1, 0.5f, RejectReason.TOO_LONG),
            Triple(RecorderBounds.MIN_SAMPLES, 0.0f, RejectReason.SILENT),
        )
        for ((total, value, reason) in cases) {
            assertEquals("training-client: the answer for $reason changed", FinishResult.Rejected(reason), take(g, PhraseKind.WAKE, total, value))
            assertEquals("training-client: a take rejected as $reason was stored", before, g.storedIds(PhraseKind.WAKE))
            assertNull("training-client: a rejected take is still recording", g.recordingKind)
        }
        assertEquals("training-client: a rejected take was encoded", encoded, fx.encoder.calls)
    }

    @Test
    fun `cancel stops the source drops the take and leaves the store as it was`() {
        val fx = fixture()
        val g = guided(fx)
        val before = g.storedIds(PhraseKind.WAKE)
        assertEquals(BeginResult.STARTED, g.begin(PhraseKind.WAKE))
        source.deliverSamples(RecorderBounds.MIN_SAMPLES)
        g.cancel()
        assertEquals("training-client: cancel did not stop the source", 1, source.stopCalls)
        assertEquals("training-client: cancel stored a sample", before, g.storedIds(PhraseKind.WAKE))
        assertNull("training-client: cancel left the take recording", g.recordingKind)
        assertEquals("training-client: no take can start after a cancel", BeginResult.STARTED, g.begin(PhraseKind.WAKE))
    }

    @Test
    fun `cancel and finish with no take running touch nothing`() {
        val g = guided(fixture())
        g.cancel()
        assertEquals("training-client: finish with no take", FinishResult.Rejected(RejectReason.NOT_RECORDING), g.finish())
        assertEquals("training-client: the source was started", 0, source.startCalls)
        assertEquals("training-client: the source was stopped", 0, source.stopCalls)
    }

    @Test
    fun `a second begin while a take runs is busy and does not touch the source`() {
        val g = guided(fixture())
        assertEquals(BeginResult.STARTED, g.begin(PhraseKind.WAKE))
        assertEquals("training-client: a second begin was not busy", BeginResult.BUSY, g.begin(PhraseKind.SEND))
        assertEquals("training-client: a second begin reached the source", 1, source.startCalls)
        assertEquals("training-client: the running kind changed", PhraseKind.WAKE, g.recordingKind)
    }

    @Test
    fun `a source that fails to start answers so and leaves no take`() {
        val g = guided(fixture())
        source.failOnStart = true
        assertEquals("training-client: a failed start was not reported", BeginResult.SOURCE_FAILED, g.begin(PhraseKind.WAKE))
        assertNull("training-client: a failed start left a take", g.recordingKind)
        source.failOnStart = false
        assertEquals("training-client: a begin after a failed start", BeginResult.STARTED, g.begin(PhraseKind.WAKE))
    }

    @Test
    fun `a take that ends when the phrase just reached its limit is not stored`() {
        val fx = fixture(wake = 19)
        val g = guided(fx)
        assertEquals(BeginResult.STARTED, g.begin(PhraseKind.WAKE))
        fx.put(PhraseKind.WAKE)
        source.deliverSamples(RecorderBounds.MIN_SAMPLES)
        assertEquals("training-client: a 21st sample was stored", FinishResult.AtLimit, g.finish())
        assertEquals("training-client: the count passed the limit", 20, g.progress(PhraseKind.WAKE).have)
    }

    @Test
    fun `a sample that cannot be stored is a typed failure and the take is over`() {
        val fx = fixture()
        val g = guided(fx)
        val blocker = File(folder.root, "wake/x1.wav")
        blocker.writeText("keep")
        assertEquals("training-client: a store failure answer", FinishResult.StoreFailed, take(g, PhraseKind.WAKE))
        assertNull("training-client: a failed store left a take", g.recordingKind)
        assertEquals("training-client: the blocking file was replaced", "keep", blocker.readText())
    }

    @Test
    fun `discarding one stored sample removes it and an unknown id is not found`() {
        val fx = fixture()
        val g = guided(fx)
        assertTrue("training-client: discard of a stored sample", g.discard(PhraseKind.WAKE, "w1") is StoreResult.Ok)
        assertEquals("training-client: the count after a discard", 9, g.progress(PhraseKind.WAKE).have)
        assertFalse("training-client: the discarded id is listed", "w1" in g.storedIds(PhraseKind.WAKE))
        assertEquals("training-client: discard of an absent id", StoreResult.NotFound, g.discard(PhraseKind.WAKE, "w1"))
        assertEquals("training-client: discard of a bad id", StoreResult.InvalidId, g.discard(PhraseKind.WAKE, "../x"))
    }

    @Test
    fun `a discarded sample the server confirmed still counts`() {
        val fx = fixture()
        val g = guided(fx)
        assertTrue(fx.store.markConfirmed(PhraseKind.WAKE, "w1") is StoreResult.Ok)
        assertTrue(g.discard(PhraseKind.WAKE, "w1") is StoreResult.Ok)
        assertEquals("training-client: a confirmed id stopped counting when its file went", 10, g.progress(PhraseKind.WAKE).have)
    }
}
