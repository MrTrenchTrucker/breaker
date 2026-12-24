package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.usecase.SendResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * With the Wake gesture setting on Keyboard only, a take that failed on Home still finds its one control: the tile
 * that sends the kept recording again at a tap comes up for it and stays while the app is open.
 */
internal class KeyboardOnlyKeptTakeTest {

    /** A take port that keeps a take while [kept] is set. */
    private class KeepingTake : TakePort {
        var kept: Boolean = false
        override val sessionState: DictationState get() = DictationState.IDLE
        override fun begin(): BeginResult = BeginResult.Recording
        override fun finish(): FinishResult = FinishResult.Failed("stand-in")
        override fun send(): SendResult? = null
        override fun cancel() {}
        override fun resetAfterTaken() {}
        override fun keptState(): KeptState = if (kept) KeptState.KEPT else KeptState.NONE
    }

    private val take = KeepingTake()
    private val tile = RecordingTile()
    private val coordinator =
        TileCoordinator(tile, ManualMain(), ManualBackground(), take, FakeModelReady(true), RecordingModelNotice(), RecordingOpener())

    /** The app is open, the setting is Keyboard only and the last keyboard has gone, so no tile is up. */
    private fun openWithoutKeyboard() {
        coordinator.keyboardTile.follow = { true }
        coordinator.onArmedChanged(true)
        coordinator.onKeyboardReading(true, true, 1000L)
        coordinator.onKeyboardReading(false, false, 2000L)
        assertFalse("app: with no keyboard up there is no tile to begin with", tile.shown)
    }

    @Test
    fun `a take that failed on Home brings the tile up and the tile offers it`() {
        openWithoutKeyboard()
        take.kept = true
        assertTrue("app: the tile must offer the recording a Home take left", coordinator.offerKeptTake {})
        assertTrue("app: the tile must be on the screen for it", tile.shown)
    }

    @Test
    fun `opening the app again keeps the tile that offers a recording`() {
        openWithoutKeyboard()
        take.kept = true
        coordinator.offerKeptTake {}
        coordinator.onArmedChanged(true)
        assertTrue("app: opening the app must not take away the one control that sends the recording", tile.shown)
        assertTrue("app: and the tile still offers it", coordinator.offersKeptTake())
    }

    @Test
    fun `without a kept recording nothing brings the tile up`() {
        openWithoutKeyboard()
        assertFalse("app: there is nothing to offer", coordinator.offerKeptTake {})
        assertFalse("app: so the tile stays away", tile.shown)
    }

    @Test
    fun `a tile the user closed is not brought back for a kept recording`() {
        openWithoutKeyboard()
        coordinator.onCloseRequested()
        take.kept = true
        assertFalse("app: the user closed the tile, so it offers nothing", coordinator.offerKeptTake {})
        assertFalse("app: and it stays closed", tile.shown)
    }
}
