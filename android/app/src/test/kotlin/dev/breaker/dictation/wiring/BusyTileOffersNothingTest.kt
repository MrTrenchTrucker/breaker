package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.usecase.SendResult
import dev.breaker.dictation.overlay.TileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tile with a take of its own under way never shows the offer of a Home take over it, although a take is kept. */
internal class BusyTileOffersNothingTest {

    /** A take port that always has a kept take and stands at [state]. */
    private class KeepingTake : TakePort {
        var state: DictationState = DictationState.IDLE
        override val sessionState: DictationState get() = state
        override fun begin(): BeginResult = BeginResult.Recording
        override fun finish(): FinishResult = FinishResult.Failed("stand-in")
        override fun send(): SendResult? = null
        override fun cancel() {}
        override fun resetAfterTaken() {}
        override fun keptState(): KeptState = KeptState.KEPT
    }

    private val take = KeepingTake()
    private val tile = RecordingTile()
    private val main = ManualMain()
    private val background = ManualBackground()
    private val coordinator =
        TileCoordinator(tile, main, background, take, FakeModelReady(true), RecordingModelNotice(), RecordingOpener())

    private fun assertNotOffered(whenItIs: String) {
        assertFalse("app: a tile must not offer a take $whenItIs", coordinator.offerKeptTake {})
        assertTrue("app: the tile must not show a failure $whenItIs", TileState.FAILED !in tile.states)
    }

    @Test
    fun `an idle tile offers the kept take`() {
        coordinator.onArmedChanged(true)
        assertTrue("app: an idle tile must offer the kept take", coordinator.offerKeptTake {})
        assertEquals("app: the tile must show the failed face", TileState.FAILED, tile.states.last())
    }

    @Test
    fun `a tile whose take records, transcribes or sends offers nothing`() {
        coordinator.onArmedChanged(true)
        for (state in listOf(DictationState.RECORDING, DictationState.TRANSCRIBING, DictationState.SENDING)) {
            take.state = state
            assertNotOffered("while the session is $state")
        }
    }

    @Test
    fun `a tile whose begin or finish is on its way offers nothing`() {
        coordinator.onArmedChanged(true)
        coordinator.onBegin()
        assertNotOffered("while its begin waits")
        background.runAll()
        main.drain()
        coordinator.onSend()
        assertNotOffered("while its finish waits")
    }
}
