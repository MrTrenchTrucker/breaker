package dev.breaker.dictation.wiring

import dev.breaker.dictation.overlay.TileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The page and the mic when a take ends outside the page: the account-change clear (takeEndedByClear, which the clear
 * hook runs after forgetSession has cancelled the guided take), and open(), which forgets a take the page still shows.
 */
class TrainingFlowClearTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    @Test
    fun `a clear while a take runs puts the mic idle, shows no running take, and the next mic tap begins a take`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertTrue("app: the take did not run before the clear", r.record().recording)
        r.wiring.forgetSession()
        r.flow.takeEndedByClear()
        r.settle()
        assertEquals("app: the clear did not put the mic idle", TileState.IDLE, r.mic.states.last())
        assertFalse("app: the page still shows a take running after the clear", r.record().recording)
        r.flow.micTap()
        r.settle()
        assertEquals("app: the tap after the clear did not begin a take", 2, r.capture.starts)
        assertEquals("app: the tap after the clear did not show the mic recording", TileState.RECORDING, r.mic.states.last())
    }

    @Test
    fun `a clear with no take running changes nothing and draws nothing`() {
        val r = rig()
        r.flow.open()
        r.settle()
        val records = r.control.records.size
        val states = r.mic.states.toList()
        r.flow.takeEndedByClear()
        r.settle()
        assertEquals("app: a clear with no take running drew a page", records, r.control.records.size)
        assertEquals("app: a clear with no take running pushed the mic", states, r.mic.states)
        assertEquals("app: a clear with no take running submitted work", 0, r.take.pending)
    }

    @Test
    fun `open ends a take the page still shows as running, so the mic is idle and the next tap begins a take`() {
        val r = rig()
        r.flow.open()
        r.settle()
        r.flow.micTap()
        r.settle()
        assertTrue("app: the take did not run before the open", r.record().recording)
        checkNotNull(r.wiring.session()).guided.cancel()
        r.flow.open()
        r.settle()
        assertEquals("app: open did not put the mic idle", TileState.IDLE, r.mic.states.last())
        assertFalse("app: open left the page showing a take running", r.record().recording)
        r.flow.micTap()
        r.settle()
        assertEquals("app: the tap after open did not begin a take", 2, r.capture.starts)
    }
}
