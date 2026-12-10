package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.usecase.SendResult
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two tile cancel sites (tile X and the switch-off) interrupt the running block before they queue their
 * cancel, exactly once each, in that order. The Home X records no interrupt. A refused submit still answers
 * the value submit answers.
 */
class TileCoordinatorCancelInterruptTest {

    /** Records each interrupt and each submit, in the order they happen. A refusing one throws on submit, after recording. */
    private class OrderedBackground : Background {
        val events: MutableList<String> = ArrayList()
        var refuse: Boolean = false
        private val queue: ArrayDeque<() -> Unit> = ArrayDeque()

        override fun submit(block: () -> Unit) {
            events.add("submit")
            if (refuse) throw IllegalStateException("background refused")
            queue.addLast(block)
        }

        override fun interruptRunning() {
            events.add("interrupt")
        }

        fun runAll() {
            while (queue.isNotEmpty()) queue.removeFirst()()
        }
    }

    /** A take that always holds a recording, so the Home X guard passes; it records its cancel. */
    private class RecordingTakeHeld : TakePort {
        var cancels: Int = 0
        override val sessionState: DictationState get() = DictationState.RECORDING
        override fun begin(): BeginResult = BeginResult.Recording
        override fun finish(): FinishResult = FinishResult.Failed("unused")
        override fun send(): SendResult? = null
        override fun cancel() { cancels += 1 }
        override fun resetAfterTaken() {}
    }

    private class Rig {
        val tile = RecordingTile()
        val main = ManualMain()
        val background = OrderedBackground()
        val take = FakeTake()
        val coordinator = TileCoordinator(tile, main, background, take, FakeModelReady(true), RecordingModelNotice(), RecordingOpener())

        init {
            coordinator.onArmedChanged(true)
            background.events.clear()
        }
    }

    @Test
    fun `tile X interrupts the running block once and before its cancel is submitted`() {
        val rig = Rig()
        rig.coordinator.onCancel()
        assertEquals("app: tile X must interrupt, then submit its cancel, once each", listOf("interrupt", "submit"), rig.background.events)
        rig.background.runAll()
        assertEquals("app: the queued cancel must still run once", 1, rig.take.cancelCalls)
    }

    @Test
    fun `switching off interrupts the running block once and before its cancel is submitted`() {
        val rig = Rig()
        rig.coordinator.onArmedChanged(false)
        assertEquals("app: switch-off must interrupt, then submit its cancel, once each", listOf("interrupt", "submit"), rig.background.events)
        rig.background.runAll()
        assertEquals("app: the queued cancel must still run once", 1, rig.take.cancelCalls)
    }

    @Test
    fun `a refused submit still answers the value that submit answers, and the interrupt is still sent first`() {
        val background = OrderedBackground()
        background.refuse = true
        val refused = TilePortCalls(RecordingTakeHeld(), FakeModelReady(true), background).interruptThenSubmit { }
        assertFalse("app: a refused submit must answer false", refused)
        assertEquals("app: the interrupt is sent before the refused submit", listOf("interrupt", "submit"), background.events)

        val accepting = OrderedBackground()
        val accepted = TilePortCalls(RecordingTakeHeld(), FakeModelReady(true), accepting).interruptThenSubmit { }
        assertTrue("app: an accepted submit must answer true", accepted)
        assertEquals(listOf("interrupt", "submit"), accepting.events)
    }

    @Test
    fun `Home X records no interrupt and still queues its cancel`() {
        val owner = TakeOwner()
        owner.begun(TakeOwnerKind.HOME)
        val background = OrderedBackground()
        val launcher = FakeLauncher()
        val controller = DictationServiceController(FakePermission(), launcher)
        val offStore = MemoryOffStore()
        offStore.off = false
        val switch = ArmedSwitch(controller, offStore)
        controller.setStateObserver { armed, reason -> switch.onStateChanged(armed, reason) }
        val take = RecordingTakeHeld()
        val adapter = HomeTakeAdapter(
            take = OwnedTakePort(take, owner, TakeOwnerKind.HOME),
            owner = owner,
            settle = TakeSettle(null, FakeTakenClipboard()),
            switch = switch,
            background = background,
            main = object : MainPost { override fun post(block: () -> Unit) = block() },
            onLine = {},
            onState = {},
        )
        adapter.onCancel()
        assertEquals("app: Home X must not interrupt; it only queues its cancel", listOf("submit"), background.events)
        background.runAll()
        assertEquals("app: the Home cancel must still run", 1, take.cancels)
    }
}
