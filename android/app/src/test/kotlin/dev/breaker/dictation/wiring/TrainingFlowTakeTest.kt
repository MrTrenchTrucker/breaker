package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.training.client.BeginResult
import dev.breaker.dictation.training.client.SampleCounts
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The answers of one take over the fakes of [TrainingFlowRig]: each rejection note, the try again and keep actions, the take that
 * met the limit, a take that could not be stored, and the begin answers that are not a start (taken, at the limit, the
 * microphone did not start). The take that is kept is in TrainingFlowTest. Real files in a temporary folder; no thread.
 */
class TrainingFlowTakeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(wavBytes: Int = 3, fixedId: String? = null): TrainingFlowRig = TrainingFlowRig(tmp.root, wavBytes, fixedId)

    /** A rig opened on the recording page, with the mic tapped and the take running. */
    private fun recording(): TrainingFlowRig {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        return r
    }

    /** A rig whose take has been stopped with the frame given, the take judged and the page drawn. */
    private fun stoppedWith(frame: FloatArray): TrainingFlowRig {
        val r = recording()
        r.capture.frame(frame)
        r.flow.micStop()
        r.settle()
        return r
    }

    @Test
    fun `a take that is too short is rejected with the too short note`() {
        val r = stoppedWith(FloatArray(100) { 0.5f })
        assertFalse("app: a short take was kept", r.record().kept)
        assertEquals("app: a short take has the wrong note", TrainingControl.NOTE_TOO_SHORT, r.record().note)
        assertEquals("app: a rejected take was stored", 0, r.record().stored)
    }

    @Test
    fun `a take that is too long is rejected with the too long note`() {
        val r = stoppedWith(FloatArray(50_000) { 0.5f })
        assertFalse("app: a long take was kept", r.record().kept)
        assertEquals("app: a long take has the wrong note", TrainingControl.NOTE_TOO_LONG, r.record().note)
    }

    @Test
    fun `a silent take is rejected with the silent note`() {
        val r = stoppedWith(FloatArray(10_000))
        assertFalse("app: a silent take was kept", r.record().kept)
        assertEquals("app: a silent take has the wrong note", TrainingControl.NOTE_SILENT, r.record().note)
    }

    @Test
    fun `try again and keep both clear the note and the kept flag`() {
        val r = stoppedWith(FloatArray(100) { 0.5f })
        assertEquals(TrainingControl.NOTE_TOO_SHORT, r.record().note)
        r.flow.onAction(TrainingControl.ACTION_TRY_AGAIN)
        r.settle()
        assertEquals("app: try again kept the note", TrainingControl.NOTE_NONE, r.record().note)
        assertFalse(r.record().kept)
        r.flow.onAction(TrainingControl.ACTION_KEEP)
        r.settle()
        assertEquals("app: keep kept the note", TrainingControl.NOTE_NONE, r.record().note)
        assertFalse("app: keep left the kept flag set", r.record().kept)
    }

    @Test
    fun `a take that reaches the limit while it runs is not kept and shows no note`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, SampleCounts.MAX_PER_PHRASE - 1)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: the take did not start below the limit", TileState.RECORDING, r.mic.states.last())
        r.seed(PhraseKind.WAKE, 1)
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.flow.micStop()
        r.settle()
        val page = r.record()
        assertFalse("app: a take that met the limit was kept", page.kept)
        assertEquals("app: a take at the limit shows a note", TrainingControl.NOTE_NONE, page.note)
        assertEquals("app: the phrase did not reach its limit", SampleCounts.MAX_PER_PHRASE, page.stored)
    }

    @Test
    fun `a usable take that cannot be stored shows the not saved note`() {
        val r = rig(fixedId = "same")
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.flow.micStop()
        r.settle()
        assertTrue("app: the first take was not kept", r.record().kept)
        r.flow.micTap()
        r.settle()
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.flow.micStop()
        r.settle()
        assertFalse("app: a take that could not be stored was kept", r.record().kept)
        assertEquals("app: a take that could not be stored has the wrong note", TrainingControl.NOTE_NOT_SAVED, r.record().note)
    }

    @Test
    fun `a tap while the guided recorder already holds a take shows the not-started note and starts nothing`() {
        val r = rig()
        r.flow.open()
        r.settle()
        assertEquals(BeginResult.STARTED, checkNotNull(r.wiring.session()).guided.begin(PhraseKind.WAKE))
        r.flow.micTap()
        r.settle()
        assertEquals("app: a tap on a guided recorder that already holds a take has the wrong note", TrainingControl.NOTE_MIC_NOT_STARTED, r.record().note)
        assertFalse("app: the page shows a take the flow did not start", r.record().recording)
        assertEquals("app: the flow pushed the mic for a refused tap", emptyList<TileState>(), r.mic.states)
    }

    @Test
    fun `a tap on a phrase at its limit starts no take and shows no note`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, SampleCounts.MAX_PER_PHRASE)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: a take started at the limit", 0, r.capture.starts)
        assertEquals("app: a tap at the limit shows a note", TrainingControl.NOTE_NONE, r.record().note)
        assertEquals("app: the mic was pushed at the limit", emptyList<TileState>(), r.mic.states)
    }

    @Test
    fun `a microphone that cannot start shows the not started note and no recording`() {
        val r = rig()
        r.capture.failStart = IllegalStateException("app: the microphone is not there")
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: a microphone that did not start has the wrong note", TrainingControl.NOTE_MIC_NOT_STARTED, r.record().note)
        assertFalse("app: the page shows a take that did not start", r.record().recording)
        assertEquals("app: the mic was pushed for a take that did not start", emptyList<TileState>(), r.mic.states)
    }
}
