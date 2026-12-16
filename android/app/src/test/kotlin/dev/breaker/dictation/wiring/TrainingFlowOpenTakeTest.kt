package dev.breaker.dictation.wiring

import dev.breaker.dictation.overlay.TileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Opening the screens while a take runs: the running take is cancelled on the take worker and the mic goes idle
 * (item 3), a tap after the open begins a new take, and an open with no take running touches nothing. Real files in
 * a temporary folder; no thread.
 */
class TrainingFlowOpenTakeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    @Test
    fun `opening the screens while a take runs stops the microphone and shows no take`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: the take did not start the capture once", 1, r.capture.starts)
        assertEquals("app: the take stopped the capture before the open", 0, r.capture.stops)
        r.flow.open()
        r.settle()
        assertEquals("app: the open did not stop the capture once", 1, r.capture.stops)
        assertEquals("app: the open did not put the mic idle", TileState.IDLE, r.mic.states.last())
        assertFalse("app: the page still shows a take running", r.record().recording)
    }

    @Test
    fun `a mic tap after opening the screens during a take begins a new take`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertEquals("app: the tap after the open did not start a second capture", 2, r.capture.starts)
        assertEquals("app: the tap after the open did not show the mic recording", TileState.RECORDING, r.mic.states.last())
    }

    @Test
    fun `opening the screens with no take running stops and starts nothing`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.open()
        r.settle()
        assertEquals("app: an open with no take started a capture", 0, r.capture.starts)
        assertEquals("app: an open with no take stopped a capture", 0, r.capture.stops)
    }
}
