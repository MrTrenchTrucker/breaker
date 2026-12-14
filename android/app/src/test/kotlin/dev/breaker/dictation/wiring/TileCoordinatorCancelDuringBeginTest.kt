package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.usecase.SendResult
import dev.breaker.dictation.host.SerialBackground
import dev.breaker.dictation.overlay.TileState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cancel while a begin is running. The cancel is the one in [TileCoordinator.onCancel]: it interrupts the
 * running begin and queues the take's cancel behind it. Five cases: (a) a cancel during a begin paints no
 * failure; (b) a cancel with nothing running changes nothing; (c) a settle in flight survives a cancel that
 * the device-failure barrier refuses; (d) a begin after a swallowed cancelled begin is painted; (e) a
 * switch-off during a cancelled begin leaves nothing for the next take. Every wait is bounded by
 * CANCEL_RIG_BOUND_SECONDS (five seconds); nothing sleeps.
 */
class TileCoordinatorCancelDuringBeginTest {

    /**
     * A take whose first begin can be held open until a cancel interrupts it. Every later begin answers
     * [nextResult]; a Recording answer sets the session to RECORDING, as the runner does.
     */
    private class InterruptibleBeginTake(private val blockFirstBegin: Boolean) : TakePort {
        @Volatile
        override var sessionState: DictationState = DictationState.IDLE

        @Volatile
        var beginCalls: Int = 0

        @Volatile
        var nextResult: BeginResult = BeginResult.Recording

        @Volatile
        var cancelCalls: Int = 0

        val started: CountDownLatch = CountDownLatch(1)

        /** Never counted down by the test: the held begin ends by the interrupt or by the bound. */
        private val gate: CountDownLatch = CountDownLatch(1)

        @Volatile
        var interruptedBegin: Boolean = false

        override fun begin(): BeginResult {
            beginCalls += 1
            if (blockFirstBegin && beginCalls == 1) {
                started.countDown()
                try {
                    gate.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    interruptedBegin = true
                    throw IllegalStateException("begin interrupted (test)")
                }
                // Reached only when the bound ran out; the test then fails on interruptedBegin.
                return BeginResult.Recording
            }
            if (nextResult == BeginResult.Recording) sessionState = DictationState.RECORDING
            return nextResult
        }

        override fun finish(): FinishResult = FinishResult.Failed("unused")

        override fun send(): SendResult? = null

        override fun cancel() {
            cancelCalls += 1
        }

        override fun resetAfterTaken() {}
    }

    /** A coordinator over the real serial worker and a take, armed when built. */
    private class WorkerRig(blockFirstBegin: Boolean) {
        val background = SerialBackground("breaker-cancel-begin-test")
        val main = ManualMain()
        val tile = RecordingTile()
        val take = InterruptibleBeginTake(blockFirstBegin)
        val coordinator = TileCoordinator(
            tile,
            main,
            background,
            take,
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
            assertTrue(
                "app: the take worker must finish its queued blocks",
                done.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS),
            )
            main.drain()
        }
    }

    @Test
    fun `cancel while the begin block runs is not shown as a failure`() {
        val rig = WorkerRig(blockFirstBegin = true)
        rig.coordinator.onBegin()
        assertTrue("app: the begin must start", rig.take.started.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS))

        rig.coordinator.onCancel()
        rig.settleWorker()

        assertTrue("app: the cancel must interrupt the running begin", rig.take.interruptedBegin)
        assertTrue("app: a cancelled begin must show no failure notice", rig.tile.notices.isEmpty())
        assertFalse("app: a cancelled begin must not paint the failure face", rig.tile.states.contains(TileState.FAILED))
        assertEquals(
            "app: the tile must end on ARMED, the face onCancel pushes for IDLE",
            TileState.ARMED,
            rig.tile.states.last(),
        )

        rig.coordinator.onBegin()
        rig.settleWorker()
        assertEquals("app: a new begin must be accepted after the cancelled one", 2, rig.take.beginCalls)
        assertEquals("app: the new begin must paint RECORDING", TileState.RECORDING, rig.tile.states.last())
    }

    @Test
    fun `cancel while nothing is running changes nothing and a later begin paints normally`() {
        val rig = WorkerRig(blockFirstBegin = false)
        rig.coordinator.onCancel()
        rig.settleWorker()
        assertEquals("app: a cancel with nothing running must reach the take once", 1, rig.take.cancelCalls)

        rig.coordinator.onBegin()
        rig.settleWorker()
        assertEquals("app: the begin after that cancel must reach the take once", 1, rig.take.beginCalls)
        assertEquals("app: the begin after that cancel must paint RECORDING", TileState.RECORDING, rig.tile.states.last())
    }

    @Test
    fun `a settle that is in flight survives a cancel the device-failure barrier refuses`() {
        val background = ManualBackground()
        val main = ManualMain()
        val tile = RecordingTile()
        val take = InterruptibleBeginTake(blockFirstBegin = false)
        take.nextResult = BeginResult.Recording
        val coordinator = TileCoordinator(
            tile,
            main,
            background,
            take,
            FakeModelReady(true),
            RecordingModelNotice(),
            RecordingOpener(),
        )
        coordinator.onArmedChanged(true)

        // The begin runs and its settle is applied (main is drained) before the failure, so the tile shows
        // the recording face and no begin is pending when the cut is taken.
        coordinator.onBegin()
        background.runAll()
        main.drain()

        assertTrue("app: the device-failure cut must be taken", coordinator.onTakeFailed())
        // The barrier is up once the failure is taken, which now needs the begin to have settled first (a
        // pending begin refuses the cut). A cancel the barrier refuses leaves the failure's settle to paint.
        assertTrue("app: the device-failure barrier must be up", coordinator.deviceFailure.running())
        val before: Int = tile.states.size

        coordinator.onCancel()
        assertEquals("app: a refused cancel must not reach the take", 0, take.cancelCalls)

        background.runAll()
        main.drain()
        assertTrue(
            "app: the device failure's sentence must still be painted after a refused cancel",
            tile.states.size > before,
        )
    }

    @Test
    fun `a begin after a swallowed cancelled begin is painted, so the flag does not outlive its begin`() {
        val rig = WorkerRig(blockFirstBegin = true)
        rig.coordinator.onBegin()
        assertTrue("app: the begin must start", rig.take.started.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS))
        rig.coordinator.onCancel()
        // The cancelled begin's own failure is swallowed here.
        rig.settleWorker()

        rig.take.nextResult = BeginResult.Failed(FAILED_SENTENCE)
        rig.coordinator.onBegin()
        rig.settleWorker()

        assertEquals("app: the begin after the swallowed one must reach the take", 2, rig.take.beginCalls)
        // The flag is cleared where its begin's settle consumes it. A switch-off is the only other clear (case e).
        assertTrue(
            "app: a later begin's own failure must still show, so the flag was cleared when its begin ended",
            rig.tile.notices.contains(FAILED_SENTENCE),
        )
    }

    @Test
    fun `a switch-off during a cancelled begin does not leave the flag for the next take`() {
        val rig = WorkerRig(blockFirstBegin = true)
        rig.coordinator.onBegin()
        assertTrue("app: the begin must start", rig.take.started.await(CANCEL_RIG_BOUND_SECONDS, TimeUnit.SECONDS))
        rig.coordinator.onCancel()

        // The switch-off makes the blocked begin's settle stale; it is dropped by the generation check.
        rig.coordinator.onArmedChanged(false)
        rig.take.nextResult = BeginResult.Failed(FAILED_SENTENCE)
        rig.coordinator.onArmedChanged(true)
        rig.settleWorker()

        rig.coordinator.onBegin()
        rig.settleWorker()

        assertEquals("app: the begin after the switch-off must reach the take", 2, rig.take.beginCalls)
        // This case kills the mutant that drops BOTH the disarm clear and the onBegin clear. Each clear alone is
        // enough to pass the test, so it cannot tell them apart: either one keeps this case green.
        assertTrue(
            "app: a begin after a switch-off must show its own failure",
            rig.tile.notices.contains(FAILED_SENTENCE),
        )
    }
}
