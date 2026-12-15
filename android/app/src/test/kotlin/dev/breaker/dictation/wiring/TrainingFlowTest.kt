package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.training.client.SampleCounts
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The recording side of the training flow over the fakes of [TrainingFlowRig]: the open page, the mic (tap, a usable take kept,
 * cancel, close), the page moves (next and back), the deletes and an unknown action. The answers of a rejected or
 * unstored take are in TrainingFlowTakeTest; the server calls and the training page are in TrainingFlowStartTest and
 * TrainingFlowTrainTest. Real files in a temporary folder; no thread.
 */
class TrainingFlowTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    /** A rig opened on the recording page, with the mic tapped and the take running. */
    private fun recording(): TrainingFlowRig {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        return r
    }

    @Test
    fun `opening with no saved job shows the recording page for the wake phrase with the stored count`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 2)
        r.flow.open()
        r.settle()
        assertTrue("app: a training page was shown with no saved job", r.control.trains.isEmpty())
        val page = r.record()
        assertEquals("app: the recording page did not start at the wake phrase", 1, page.phrase)
        assertEquals("app: the wake phrase count is wrong", 2, page.stored)
        assertEquals("app: the minimum is not the training minimum", SampleCounts.MIN_PER_PHRASE, page.minimum)
        assertTrue("app: two recordings are not counted as any stored", page.anyStored)
        assertFalse("app: a phrase below its minimum offers the next page", page.canNext)
        assertEquals("app: a note shows on a fresh page", TrainingControl.NOTE_NONE, page.note)
        assertFalse("app: a take runs on a fresh page", page.recording)
    }

    @Test
    fun `a tap on the mic starts a take on the take worker and the mic shows recording`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        assertEquals("app: the tap did not go to the take worker", 1, r.take.pending)
        assertEquals("app: the mic changed before the take began", emptyList<TileState>(), r.mic.states)
        r.settle()
        assertEquals("app: the mic did not show recording", listOf(TileState.RECORDING), r.mic.states)
        assertEquals("app: the microphone was not started once", 1, r.capture.starts)
        assertTrue("app: the page does not show a take running", r.record().recording)
    }

    @Test
    fun `stopping a usable take keeps it, sends the mic idle and counts the take`() {
        val r = recording()
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.flow.micStop()
        r.settle()
        assertEquals("app: the mic did not go idle after the stop", TileState.IDLE, r.mic.states.last())
        assertEquals("app: the microphone was not stopped once", 1, r.capture.stops)
        val page = r.record()
        assertTrue("app: a usable take is not shown as kept", page.kept)
        assertEquals("app: a kept take shows a note", TrainingControl.NOTE_NONE, page.note)
        assertEquals("app: the kept take is not counted", 1, page.stored)
        assertFalse("app: the page still shows a take running", page.recording)
    }

    @Test
    fun `cancelling a take sends the mic idle, ends the take and keeps nothing`() {
        val r = recording()
        r.flow.micCancel()
        assertEquals("app: the mic did not go idle on cancel", TileState.IDLE, r.mic.states.last())
        r.settle()
        assertEquals("app: the cancel did not stop the microphone once", 1, r.capture.stops)
        val page = r.record()
        assertFalse("app: the page shows a take still running", page.recording)
        assertFalse("app: a cancelled take is shown as kept", page.kept)
        assertEquals("app: a cancelled take shows a note", TrainingControl.NOTE_NONE, page.note)
        assertEquals("app: a cancelled take was stored", 0, page.stored)
    }

    @Test
    fun `closing the screens while a take runs cancels it, and closing with no take touches nothing`() {
        val r = recording()
        r.flow.closed()
        assertEquals("app: closing did not send the mic idle", TileState.IDLE, r.mic.states.last())
        r.settle()
        assertEquals("app: closing did not stop the microphone once", 1, r.capture.stops)
        val pushed = r.mic.states.size
        r.flow.closed()
        assertEquals("app: closing with no take submitted work", 0, r.take.pending)
        assertEquals("app: closing with no take pushed the mic", pushed, r.mic.states.size)
    }

    @Test
    fun `next moves from the wake phrase to the send phrase and then to the training page`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertEquals("app: next did not move to the send phrase", 2, r.record().phrase)
        assertTrue("app: the training page showed before the send phrase was done", r.control.trains.isEmpty())
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertEquals("app: the training page did not start idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: the training page showed a failure at the start", TrainingControl.FAIL_NONE, r.train().failure)
        assertEquals("app: the training page showed a confirmation at the start", TrainingControl.CONFIRM_NONE, r.train().confirm)
    }

    @Test
    fun `back on the training page returns true and draws the recording page, back on the recording page returns false`() {
        val r = rig()
        r.flow.open()
        r.settle()
        assertFalse("app: back on the recording page did not return false", r.flow.back())
        assertEquals("app: back on the recording page drew a page", 1, r.control.records.size)
        r.toTrainingPage()
        val recordsBefore = r.control.records.size
        assertTrue("app: back on the training page did not return true", r.flow.back())
        r.settle()
        assertTrue("app: back did not draw the recording page", r.control.records.size > recordsBefore)
        assertEquals("app: back did not return to the send phrase", 2, r.record().phrase)
    }

    /**
     * No take is kept here, so the flow falls back to the last of the sorted ids. The ids are s0, s1, s2, which are in
     * creation order, so this passes for either rule (the last kept take, or the last sorted id). TrainingFlowDeleteLastTest
     * uses ids that are not in creation order and is the test that tells the two rules apart.
     */
    @Test
    fun `delete last removes the newest recording of the phrase and says so`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 3)
        r.flow.open()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.settle()
        assertEquals("app: delete last did not count one less", 2, r.record().stored)
        assertEquals("app: delete last did not say deleted", TrainingControl.NOTE_DELETED, r.record().note)
        assertEquals("app: the newest recording is still there", listOf("s0", "s1"), checkNotNull(r.wiring.session()).store.list(PhraseKind.WAKE))
    }

    @Test
    fun `delete last with nothing stored says the delete failed`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.settle()
        assertEquals("app: delete last with nothing stored did not say failed", TrainingControl.NOTE_DELETE_FAILED, r.record().note)
        assertEquals("app: the count moved with nothing stored", 0, r.record().stored)
    }


    @Test
    fun `an action name the page does not know changes nothing and starts no work`() {
        val r = rig()
        r.flow.open()
        r.settle()
        val records = r.control.records.size
        r.flow.onAction("training-not-an-action")
        r.flow.onAction("")
        assertEquals("app: an unknown action started work on the take worker", 0, r.take.pending)
        assertEquals("app: an unknown action started work on the server worker", 0, r.io.pending)
        r.settle()
        assertEquals("app: an unknown action drew a page", records, r.control.records.size)
        assertTrue("app: an unknown action drew a training page", r.control.trains.isEmpty())
    }
}
