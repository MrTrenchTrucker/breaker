package dev.breaker.dictation.wiring

import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A take whose begin answer is still pending when the page lets go of it: the screens close, the cross is tapped, or the
 * screens open again. Each of those ends the capture and records nothing. The controls show that a take with no cancel
 * still records, that a take after a cancelled begin still records, and that a close with nothing pending touches nothing.
 * Real files in a temporary folder; no thread.
 */
class TrainingFlowPendingBeginTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    /** A rig opened on the recording page, with no take started. */
    private fun opened(): TrainingFlowRig {
        val r = rig()
        r.flow.open()
        r.settle()
        return r
    }

    @Test
    fun `a begin pending when the screens close ends the capture and records nothing`() {
        val r = opened()
        r.flow.micTap()
        r.flow.closed()
        r.settle()
        assertEquals("app: the capture was not started once", 1, r.capture.starts)
        assertEquals("app: the capture was not stopped once", 1, r.capture.stops)
        assertFalse("app: a recording state was drawn", r.mic.states.contains(TileState.RECORDING))
        assertEquals("app: the mic was not left idle", TileState.IDLE, r.mic.states.last())
        assertEquals("app: a take left a note", TrainingControl.NOTE_NONE, r.record().note)
    }

    @Test
    fun `a begin pending when the cross is tapped ends the capture and records nothing`() {
        val r = opened()
        r.flow.micTap()
        r.flow.micCancel()
        r.settle()
        assertEquals("app: the capture was not started once", 1, r.capture.starts)
        assertEquals("app: the capture was not stopped once", 1, r.capture.stops)
        assertFalse("app: a recording state was drawn", r.mic.states.contains(TileState.RECORDING))
        assertEquals("app: the mic was not left idle", TileState.IDLE, r.mic.states.last())
        assertEquals("app: a take left a note", TrainingControl.NOTE_NONE, r.record().note)
    }

    @Test
    fun `a begin pending when the screens open again ends the capture and records nothing`() {
        val r = opened()
        r.flow.micTap()
        r.flow.open()
        r.settle()
        assertEquals("app: the capture was not started once", 1, r.capture.starts)
        assertEquals("app: the capture was not stopped once", 1, r.capture.stops)
        assertFalse("app: a recording state was drawn", r.mic.states.contains(TileState.RECORDING))
        assertEquals("app: the mic was not left idle", TileState.IDLE, r.mic.states.last())
    }

    @Test
    fun `a begin with no cancel still records`() {
        val r = opened()
        r.flow.micTap()
        r.settle()
        assertEquals("app: the capture was not started once", 1, r.capture.starts)
        assertEquals("app: a take with no cancel was stopped", 0, r.capture.stops)
        assertEquals("app: a take with no cancel did not show recording", TileState.RECORDING, r.mic.states.last())
    }

    @Test
    fun `a take after a cancelled begin still records`() {
        val r = opened()
        r.flow.micTap()
        r.flow.closed()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: the take after a cancelled begin was not started", 2, r.capture.starts)
        assertEquals("app: the cancelled begin was not stopped once", 1, r.capture.stops)
        assertEquals("app: the take after a cancelled begin did not show recording", TileState.RECORDING, r.mic.states.last())
    }

    @Test
    fun `closed with nothing pending and nothing recording touches nothing`() {
        val r = opened()
        r.flow.closed()
        r.settle()
        assertEquals("app: a close with nothing pending started a capture", 0, r.capture.starts)
        assertEquals("app: a close with nothing pending stopped a capture", 0, r.capture.stops)
    }
}
