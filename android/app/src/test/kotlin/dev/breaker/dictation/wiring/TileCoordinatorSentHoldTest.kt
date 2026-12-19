package dev.breaker.dictation.wiring

import dev.breaker.dictation.overlay.TileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone-written take ends on the orange look (SENT_LOCAL). That look holds for a short time after the send and then
 * settles to the armed look; a new take or a cancel drops the hold. The timer is the fake delayed queue, so no real time
 * passes.
 */
class TileCoordinatorSentHoldTest {

    private class Rig {
        val tile = RecordingTile()
        val main = ManualMain()
        val background = ManualBackground()
        val take = FakeTake()
        val delayed = FakeDelayedPost()
        val coordinator = TileCoordinator(
            tile, main, background, take, FakeModelReady(true), RecordingModelNotice(), RecordingOpener(),
            RecordingClipboard(), {}, RecordingHistory(), delayed,
        )

        init {
            coordinator.onArmedChanged(true)
        }

        fun settle() {
            var passes = 0
            while (background.pending > 0 || main.pending > 0) {
                passes += 1
                check(passes <= 1_000) { "app: the hold rig did not settle" }
                background.runAll()
                main.drain()
            }
        }

        /** One take whose text the phone wrote after the server path failed, sent. */
        fun phoneWrittenSend() {
            take.finishResult = FinishResult.ReadyToSend(tileTranscription("Breaker breaker").copy(serverPathFailed = true))
            coordinator.onBegin()
            settle()
            coordinator.onSend()
            settle()
        }
    }

    @Test
    fun `a phone-written take holds its orange look for a while and then settles to the armed look`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        assertEquals(TileState.SENT_LOCAL, rig.tile.states.last())
        assertEquals("the finished look is held by one timed post", 1, rig.delayed.posts.size)
        rig.delayed.advance(SENT_LOCAL_HOLD_MS)
        assertEquals(TileState.ARMED, rig.tile.states.last())
    }

    @Test
    fun `the orange look holds for six seconds, and no shorter`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        val post = rig.delayed.posts.single()
        assertEquals("the hold length is six seconds", 6_000L, SENT_LOCAL_HOLD_MS)
        assertEquals("the hold is due six seconds after the send, from a rig that starts at time zero", 6_000L, post.dueAt)
        rig.delayed.advance(5_999L)
        assertEquals("orange one millisecond short of six seconds", TileState.SENT_LOCAL, rig.tile.states.last())
        rig.delayed.advance(1L)
        assertEquals(TileState.ARMED, rig.tile.states.last())
    }

    @Test
    fun `a new take drops the hold, so a late hold never resets the next take`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        assertEquals("the finished look is held by one timed post", 1, rig.delayed.posts.size)
        rig.coordinator.onBegin()
        rig.settle()
        assertEquals("the new take cancels the hold", true, rig.delayed.posts.single().cancelled)
        val during = rig.tile.states.last()
        rig.delayed.advance(SENT_LOCAL_HOLD_MS * 2)
        assertEquals("the late hold changes nothing", during, rig.tile.states.last())
    }

    @Test
    fun `a green sent is not held, so the armed look comes at once`() {
        val rig = Rig()
        rig.take.finishResult = FinishResult.ReadyToSend(tileTranscription("Breaker breaker"))
        rig.coordinator.onBegin()
        rig.settle()
        rig.coordinator.onSend()
        rig.settle()
        assertEquals("a green sent has no timed hold", 0, rig.delayed.posts.size)
        assertEquals(TileState.SENT, rig.tile.states.last())
    }

    @Test
    fun `a tap on the held look drops the hold`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        rig.coordinator.onTap()
        assertTrue("the tap cancels the hold", rig.delayed.posts.single().cancelled)
    }

    @Test
    fun `a cancel drops the hold`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        rig.coordinator.onCancel()
        assertTrue("the cancel cancels the hold", rig.delayed.posts.single().cancelled)
    }

    @Test
    fun `switching off drops the hold`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        rig.coordinator.onArmedChanged(false)
        assertTrue("the switch-off cancels the hold", rig.delayed.posts.single().cancelled)
    }

    @Test
    fun `a failed send while the hold is pending cancels the hold`() {
        val rig = Rig()
        rig.phoneWrittenSend()
        rig.take.sendResult = null
        rig.coordinator.onSend()
        rig.settle()
        assertTrue("the failure cancels the hold", rig.delayed.posts.first().cancelled)
    }
}
