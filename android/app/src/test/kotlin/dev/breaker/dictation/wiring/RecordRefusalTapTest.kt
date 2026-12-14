package dev.breaker.dictation.wiring

import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.HomeControl
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The two tap gates take their sentence from the record gate (issue #718): a server refusal shows the
 * server sentence and raises no missing-model notification; a model refusal is unchanged; a gate that
 * answers ready begins the take with no phone model at all.
 */
internal class RecordRefusalTapTest {

    /** A gate with a fixed answer; [line] null means ready. */
    private class FixedGate(private val line: String?) : ModelReady {
        override fun isReady(): Boolean = line == null
        override fun refusal(): String? = line
    }

    private fun coordinatorWith(gate: ModelReady): Triple<TileCoordinator, RecordingTile, RecordingModelNotice> {
        val tile = RecordingTile()
        val notice = RecordingModelNotice()
        val c = TileCoordinator(tile, ManualMain(), ManualBackground(), FakeTake(), gate, notice, RecordingOpener(), RecordingClipboard(), {}, RecordingHistory())
        c.onArmedChanged(true)
        return Triple(c, tile, notice)
    }

    @Test
    fun `the tile shows the server sentence and no missing-model notification`() {
        val (c, tile, notice) = coordinatorWith(FixedGate(ModelSentences.NO_SERVER_ADDRESS))
        c.onBegin()
        assertEquals("app: the tile must show the gate's sentence", listOf(ModelSentences.NO_SERVER_ADDRESS), tile.notices)
        assertEquals("app: no missing-model notification for a server refusal", 0, notice.calls.count { it == "missing" })
    }

    @Test
    fun `the tile still shows the model sentence and the notification for a model refusal`() {
        val (c, tile, notice) = coordinatorWith(FixedGate(ModelSentences.NO_MODEL))
        c.onBegin()
        assertEquals(listOf(ModelSentences.NO_MODEL), tile.notices)
        assertEquals("app: the missing-model notification stays for a model refusal", 1, notice.calls.count { it == "missing" })
    }

    @Test
    fun `a ready gate with no phone model begins the take on the tile`() {
        val tile = RecordingTile()
        val background = ManualBackground()
        val take = FakeTake()
        val c = TileCoordinator(tile, ManualMain(), background, take, FixedGate(null), RecordingModelNotice(), RecordingOpener(), RecordingClipboard(), {}, RecordingHistory())
        c.onArmedChanged(true)
        c.onBegin()
        background.runAll()
        assertEquals("app: the take must be begun once", 1, take.beginCalls)
    }

    @Test
    fun `the home tap shows the gate's sentence and begins nothing`() {
        val home = GateHomeControl()
        val take = FakeHomeTake(CountingCommitter(), ArrayList())
        val controller = DictationServiceController(FakePermission(), FakeLauncher())
        val switch = ArmedSwitch(controller, MemoryOffStore())
        val wiring = HomeTakeWiring(
            take = { take },
            history = { InMemoryHistoryStore(ArrayList()) },
            clipboard = FakeTakenClipboard(),
            switch = switch,
            owner = TakeOwner(),
            background = FakeBackground(),
            main = FakeMainPost(),
            modelReady = { false },
            refusal = { ModelSentences.NO_SERVER_ADDRESS },
        )
        wiring.attach(home)
        wiring.onTap()
        assertEquals("app: Home must show the gate's sentence", listOf<String?>(ModelSentences.NO_SERVER_ADDRESS), home.lines)
        assertEquals("app: Home must begin nothing", 0, take.beginCount)
    }

    @Test
    fun `the home tap begins the take when the gate is ready with no phone model`() {
        val take = FakeHomeTake(CountingCommitter(), ArrayList())
        val controller = DictationServiceController(FakePermission(), FakeLauncher())
        val wiring = HomeTakeWiring(
            take = { take },
            history = { InMemoryHistoryStore(ArrayList()) },
            clipboard = FakeTakenClipboard(),
            switch = ArmedSwitch(controller, MemoryOffStore()),
            owner = TakeOwner(),
            background = FakeBackground(),
            main = FakeMainPost(),
            modelReady = { false },
            refusal = { null },
        )
        wiring.attach(GateHomeControl())
        wiring.onTap()
        assertEquals("app: a ready gate must begin the take with no phone model", 1, take.beginCount)
    }
}

/** A [HomeControl] that records every line it is given. */
private class GateHomeControl : HomeControl {
    val lines: MutableList<String?> = ArrayList()

    override fun showLine(line: String?) {
        lines.add(line)
    }

    override fun showRecording(recording: Boolean) {}

    override fun refresh() {}
}
