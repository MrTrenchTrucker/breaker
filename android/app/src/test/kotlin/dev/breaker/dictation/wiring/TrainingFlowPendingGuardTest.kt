package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The take guards around a pending begin: a next tap is refused while a begin is pending (item 1), a second mic tap
 * queues no second begin (item 2), and a refused submit leaves the mic free for the next tap (the order in micTap).
 * Real files in a temporary folder; no thread.
 */
class TrainingFlowPendingGuardTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    @Test
    fun `a next tap while a begin is pending keeps the wake phrase`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 10)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        assertEquals("app: the next tap queued work while a begin is pending", 1, r.take.pending)
        r.settle()
        assertEquals("app: the next tap moved the phrase while a begin is pending", 1, r.record().phrase)
        assertEquals("app: the begin did not start the capture once", 1, r.capture.starts)
        assertTrue("app: the page does not show a take running", r.record().recording)
    }

    @Test
    fun `a next tap while a begin is pending on the send phrase does not open the training page`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 10)
        r.seed(PhraseKind.SEND, 10)
        r.flow.open()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        r.flow.micTap()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertTrue("app: the training page opened while a begin is pending", r.control.trains.isEmpty())
        assertEquals("app: the phrase is not the send phrase", 2, r.record().phrase)
        assertEquals("app: the begin did not start the capture once", 1, r.capture.starts)
    }

    @Test
    fun `a next tap after the take is stopped moves to the send phrase`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 10)
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        r.capture.frame(FloatArray(10_000) { 0.5f })
        r.flow.micStop()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertEquals("app: next did not move to the send phrase", 2, r.record().phrase)
        assertEquals("app: next did not clear kept", false, r.record().kept)
    }

    @Test
    fun `a second mic tap while a begin is pending queues no second begin`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.flow.micTap()
        assertEquals("app: the second tap queued a second begin", 1, r.take.pending)
        r.settle()
        assertEquals("app: the second begin left a note", TrainingControl.NOTE_NONE, r.record().note)
        assertEquals("app: the second tap started a second capture", 1, r.capture.starts)
    }

    @Test
    fun `a mic tap that could not be queued leaves the mic free for the next tap`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.take.submitError = IllegalStateException("app: the take worker refused the block")
        try {
            r.flow.micTap()
            fail("app: the refused submit did not reach the caller")
        } catch (expected: IllegalStateException) {
            // the refusal is the point of this test
        }
        r.take.submitError = null
        r.flow.micTap()
        r.settle()
        assertEquals("app: the tap after the refusal did not start a capture", 1, r.capture.starts)
    }
}
