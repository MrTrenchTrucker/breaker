package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.host.SerialBackground
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End to end with the REAL [SerialBackground]: the take runs through the real runner and use case, its server
 * attempt blocks interruptibly, and the cancel comes from the tile (X) or from the switch-off. Each test asserts
 * that the blocked server call is interrupted promptly, that the phone engine is never called, and that the
 * queued cancel runs and leaves the RUNNER idle. The tile's painted state is not asserted here.
 * Every wait is bounded by five seconds.
 */
class TileCancelEndToEndTest {

    /** A tile, a real serial worker, a real take through the runner, and the coordinator over them. */
    private class Harness {
        val server = InterruptibleServer()
        val rig = CancelRig(server)
        val background = SerialBackground("breaker-e2e-test")
        val main = ManualMain()
        val tile = RecordingTile()
        val coordinator = TileCoordinator(
            tile,
            main,
            background,
            TakePortAdapter(rig.runner),
            FakeModelReady(true),
            RecordingModelNotice(),
            RecordingOpener(),
        )

        init {
            coordinator.onArmedChanged(true)
        }

        /** Waits, bounded, until every block queued so far has run on the real worker, then drains the main queue. */
        fun settleWorker() {
            val done = CountDownLatch(1)
            background.submit { done.countDown() }
            assertTrue("app: the take worker must finish its queued blocks", done.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS))
            main.drain()
        }

        fun close() {
            rig.close()
        }
    }

    private fun assertCancelledTake(h: Harness) {
        assertTrue(
            "app: the blocked server call must be interrupted promptly",
            h.server.interrupted.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS),
        )
        h.settleWorker()
        assertEquals("app: no phone model is loaded after the cancel", 0, h.rig.loader.loads)
        assertEquals("app: no phone decode starts after the cancel", 0, h.rig.recognizer.decodes)
        assertEquals("app: the queued cancel must leave the runner idle", DictationState.IDLE, h.rig.runner.sessionState)
    }

    @Test
    fun `tile X interrupts a blocked server attempt and no phone fallback starts`() {
        val h = Harness()
        try {
            h.coordinator.onBegin()
            h.settleWorker()
            assertEquals("app: the take must be recording before the send", DictationState.RECORDING, h.rig.runner.sessionState)
            h.rig.speak()

            h.coordinator.onSend()
            assertTrue("app: the server attempt must start", h.server.entered.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS))

            h.coordinator.onCancel()
            assertCancelledTake(h)
        } finally {
            h.close()
        }
    }

    @Test
    fun `switching off interrupts a blocked server attempt and no phone fallback starts`() {
        val h = Harness()
        try {
            h.coordinator.onBegin()
            h.settleWorker()
            assertEquals("app: the take must be recording before the send", DictationState.RECORDING, h.rig.runner.sessionState)
            h.rig.speak()

            h.coordinator.onSend()
            assertTrue("app: the server attempt must start", h.server.entered.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS))

            h.coordinator.onArmedChanged(false)
            assertCancelledTake(h)
        } finally {
            h.close()
        }
    }
}
