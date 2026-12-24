package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.model.WakeGestureMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * With the Wake gesture setting on Keyboard only, the tile goes with the keyboard, whoever put it up: the opened app,
 * a shake or the keyboard itself. With the other choices only a keyboard that brought the tile up takes it down.
 */
class KeyboardOnlyTileTest {

    private fun hides(r: TileRig): Int = r.tile.calls.count { it == "hide" }

    /** A rig with the setting answered by [follow], not switched on yet. */
    private fun rig(follow: () -> Boolean): TileRig {
        val r = TileRig(arm = false)
        r.coordinator.keyboardTile.follow = follow
        return r
    }

    /** One keyboard reading, with everything it posts run. */
    private fun TileRig.keyboard(up: Boolean, timeMs: Long) {
        coordinator.onKeyboardReading(up, true, timeMs)
        settle()
    }

    /** The app comes to the front with dictation switched on. */
    private fun TileRig.openApp() {
        coordinator.onArmedChanged(true)
        settle()
    }

    @Test
    fun `a tile the opened app put up goes when the keyboard goes`() {
        val r = rig { true }
        r.openApp()
        assertTrue("app: before any keyboard reading the opened app shows the tile", r.tile.shown)
        r.keyboard(up = true, timeMs = 1000L)
        assertTrue("app: the tile stays while the keyboard is up", r.tile.shown)
        r.keyboard(up = false, timeMs = 2000L)
        assertFalse("app: with Keyboard only the tile must go with the keyboard, also when the app put it up", r.tile.shown)
    }

    @Test
    fun `it comes and goes with every further keyboard`() {
        val r = rig { true }
        r.openApp()
        for (round in 1L..4L) {
            r.keyboard(up = true, timeMs = round * 2000L)
            assertTrue("app: round $round, the keyboard must bring the tile", r.tile.shown)
            r.keyboard(up = false, timeMs = round * 2000L + 1000L)
            assertFalse("app: round $round, the keyboard must take the tile along", r.tile.shown)
        }
    }

    @Test
    fun `opening the app without a keyboard leaves no tile on the screen`() {
        val r = rig { true }
        r.openApp()
        r.keyboard(up = true, timeMs = 1000L)
        r.keyboard(up = false, timeMs = 2000L)
        r.tile.calls.clear()
        r.openApp()
        assertFalse("app: with no keyboard up the opened app must not leave the tile on the screen", r.tile.shown)
        assertEquals("app: the tile is asked for once, so a missing permission is still noticed", listOf("show", "hide"), r.tile.calls.filter { it == "show" || it == "hide" })
    }

    @Test
    fun `opening the app with the keyboard up keeps the tile`() {
        val r = rig { true }
        r.openApp()
        r.keyboard(up = true, timeMs = 1000L)
        r.openApp()
        assertTrue("app: a keyboard is up, so the tile stays", r.tile.shown)
        r.keyboard(up = false, timeMs = 2000L)
        assertFalse("app: and it goes with that keyboard", r.tile.shown)
    }

    @Test
    fun `a phone that never reports its keyboard shows the tile as before`() {
        val r = rig { true }
        r.openApp()
        r.openApp()
        assertTrue("app: without a single keyboard reading the tile could never come back, so it stays", r.tile.shown)
        assertEquals("app: nothing hides it", 0, hides(r))
    }

    @Test
    fun `a tile brought back by a shake goes when the keyboard goes`() {
        val r = rig { true }
        r.openApp()
        r.keyboard(up = true, timeMs = 1000L)
        r.coordinator.onCloseRequested()
        r.coordinator.onShake()
        r.settle()
        assertTrue("app: the shake brings the closed tile back", r.tile.shown)
        r.keyboard(up = false, timeMs = 2000L)
        assertFalse("app: the tile a shake brought back must go with the keyboard", r.tile.shown)
    }

    @Test
    fun `a take is never cut and the tile goes when it has ended`() {
        val r = rig { true }
        r.openApp()
        r.keyboard(up = true, timeMs = 1000L)
        r.startRecording()
        r.keyboard(up = false, timeMs = 2000L)
        assertTrue("app: the tile stays while the take records", r.tile.shown)
        r.openApp()
        assertTrue("app: opening the app during the take does not take the tile away either", r.tile.shown)
        r.take.sessionState = DictationState.IDLE
        r.coordinator.onTakeEnded()
        r.settle()
        assertFalse("app: the tile goes when the take has ended and no keyboard is up", r.tile.shown)
    }

    @Test
    fun `with the other choices a tile the app put up stays when the keyboard goes`() {
        val r = rig { false }
        r.openApp()
        r.keyboard(up = true, timeMs = 1000L)
        r.keyboard(up = false, timeMs = 2000L)
        r.openApp()
        assertTrue("app: with Always the tile stays where the app put it", r.tile.shown)
        assertEquals("app: nothing hides it", 0, hides(r))
    }

    @Test
    fun `the setting is read at every keyboard and a reading that fails counts as the other choices`() {
        var answer: () -> Boolean = { false }
        val r = rig { answer() }
        r.openApp()
        r.keyboard(up = true, timeMs = 1000L)
        r.keyboard(up = false, timeMs = 2000L)
        assertTrue("app: with Always the tile stays", r.tile.shown)
        answer = { throw IllegalStateException("no settings") }
        r.keyboard(up = true, timeMs = 3000L)
        r.keyboard(up = false, timeMs = 4000L)
        assertTrue("app: a setting that cannot be read must not take the tile away", r.tile.shown)
        answer = { true }
        r.keyboard(up = true, timeMs = 5000L)
        r.keyboard(up = false, timeMs = 6000L)
        assertFalse("app: Keyboard only must hold from the next keyboard on", r.tile.shown)
    }

    @Test
    fun `only the choice Keyboard only makes the tile follow the keyboard`() {
        var mode: WakeGestureMode = WakeGestureMode.ALWAYS
        val gate = WakeGestureGate(mode = { mode }, keyboardUp = { false })
        assertFalse("app: Always does not follow the keyboard", gate.tileFollowsKeyboard())
        mode = WakeGestureMode.OFF
        assertFalse("app: Off does not follow the keyboard", gate.tileFollowsKeyboard())
        mode = WakeGestureMode.KEYBOARD_ONLY
        assertTrue("app: Keyboard only follows the keyboard, read live", gate.tileFollowsKeyboard())
    }
}
