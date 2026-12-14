package dev.breaker.dictation.wiring

import dev.breaker.dictation.overlay.TileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cancel while a finish is running. The cancel is the one in [TileCoordinator.onCancel]: it pushes the
 * idle face and, when no begin is pending, bumps the generation so the finish's late settle (its epoch
 * guard) no longer paints. Three cases: (a) a cancel during a running finish drops the stale settle and
 * leaves the tile on the armed face with no SENT and no failure after it; (b) the control, the same drive
 * with no cancel, paints SENT, so the test can tell the difference; (c) a cancel during a pending begin
 * does not bump, so the next begin still starts and paints. The rig is fully synchronous (ManualBackground,
 * ManualMain); nothing sleeps and no thread is waited on.
 */
class TileCoordinatorCancelDuringFinishTest {

    @Test
    fun `a cancel during a running finish drops the stale settle`() {
        val rig = TileRig()
        rig.startRecording()
        rig.coordinator.onSend()
        val beforeCancel: Int = rig.tile.states.size
        rig.coordinator.onCancel()
        val idleFace: Int = rig.tile.states.size
        rig.background.runAll()
        rig.main.drain()

        assertEquals(
            "app: the tile must end on the armed face the cancel pushes for the idle session",
            TileState.ARMED,
            rig.tile.states.last(),
        )
        assertFalse(
            "app: a cancelled finish must not paint SENT after the cancel",
            rig.tile.states.subList(idleFace, rig.tile.states.size).contains(TileState.SENT),
        )
        assertFalse(
            "app: a cancelled finish must not paint FAILED after the cancel",
            rig.tile.states.subList(idleFace, rig.tile.states.size).contains(TileState.FAILED),
        )
        assertTrue("app: the cancel must have painted the idle face", idleFace > beforeCancel)
    }

    @Test
    fun `the same drive with no cancel paints SENT`() {
        val rig = TileRig()
        rig.startRecording()
        rig.coordinator.onSend()
        rig.background.runAll()
        rig.main.drain()
        assertEquals(
            "app: a finish that is not cancelled must paint SENT",
            TileState.SENT,
            rig.tile.states.last(),
        )
    }

    @Test
    fun `a cancel during a pending begin still lets the next begin start and paint`() {
        val rig = TileRig()
        rig.coordinator.onBegin()
        // The begin is queued but not run, so beginPending is still true when the cancel lands.
        rig.coordinator.onCancel()
        rig.background.runAll()
        rig.main.drain()
        // The cancelled begin's own settle is swallowed and clears the flag, so the next begin is not refused.
        rig.coordinator.onBegin()
        rig.background.runAll()
        rig.main.drain()
        assertEquals("app: the begin after the cancelled one must reach the take", 2, rig.take.beginCalls)
        assertEquals(
            "app: the begin after the cancelled one must paint RECORDING",
            TileState.RECORDING,
            rig.tile.states.last(),
        )
    }
}
