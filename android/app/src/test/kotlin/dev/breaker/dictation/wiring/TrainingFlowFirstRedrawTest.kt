package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The time from a confirmed delete to the first page drawn after it. The flow and the wiring are the real ones; each
 * delete call of the server moves a hand-driven clock forward by [SERVER_MS], and every page is stamped with that
 * clock. No thread, no sleep and no real wait.
 */
class TrainingFlowFirstRedrawTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The hand-driven clock: only the server calls move it. */
    private class HandClock { var ms: Long = 0L }

    /** The rig's server, whose two delete calls take [SERVER_MS] of [clock] each. */
    private class SlowDeletes(private val inner: FakeFlowServer, private val clock: HandClock) : TrainingServer by inner {
        override fun deleteMySamples(): TrainingResult<Unit> { clock.ms += SERVER_MS; return inner.deleteMySamples() }

        override fun deleteMyModel(): TrainingResult<Unit> { clock.ms += SERVER_MS; return inner.deleteMyModel() }
    }

    /** The rig's pages, each stamped with the time of [clock] it is drawn at. */
    private class StampedPages(private val inner: FakeFlowControl, private val clock: HandClock) : TrainingControl by inner {
        val stamps: MutableList<Long> = ArrayList()

        override fun showRecord(facts: TrainingControl.RecordFacts) { stamps.add(clock.ms); inner.showRecord(facts) }

        override fun showTrain(facts: TrainingControl.TrainFacts) { stamps.add(clock.ms); inner.showTrain(facts) }
    }

    /** Opens on a finished job, asks [ask], confirms with [yes], and checks when the first page after the confirm came. */
    private fun checkFirstRedraw(ask: String, yes: String) {
        val r = TrainingFlowRig(tmp.root)
        val clock = HandClock()
        val pages = StampedPages(r.control, clock)
        val wiring = TrainingWiring(
            filesDir = tmp.root,
            accountId = { TrainingFlowRig.ACCOUNT },
            server = SlowDeletes(r.server, clock),
            mic = r.sampleMic,
            io = r.io,
            install = UserModelInstall(r.take, r.slot, {}, {}, { false }),
        )
        val flow = TrainingFlow(
            wiring = wiring,
            control = pages,
            mic = r.mic,
            main = r.main,
            work = r.take,
            io = r.io,
            delayed = r.delayed,
            plainHttp = { false },
            installModel = { _, done -> done(UserModelInstallResult.Installed(false)) },
            usingTrained = { false },
        )
        r.seed(PhraseKind.WAKE, 2)
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        flow.open()
        r.settle()
        flow.onAction(ask)
        r.settle()
        assertEquals("app: the clock moved before the confirm", 0L, clock.ms)
        val before: Int = pages.stamps.size
        flow.onAction(yes)
        r.settle()
        assertEquals("app: the two delete calls did not take their time on the clock", 2 * SERVER_MS, clock.ms)
        assertTrue("app: no page came after $yes", pages.stamps.size > before)
        val first: Long = pages.stamps[before]
        assertEquals(
            "app: the first page after $yes came at $first ms of the server clock. It must come at 0 ms; a page that " +
                "waits for both server answers comes at ${2 * SERVER_MS} ms",
            0L, first,
        )
    }

    @Test
    fun `the first page after a confirmed train again comes before the server answers`() {
        checkFirstRedraw(TrainingControl.ACTION_AGAIN, TrainingControl.ACTION_AGAIN_YES)
    }

    @Test
    fun `the first page after a confirmed delete everything comes before the server answers`() {
        checkFirstRedraw(TrainingControl.ACTION_EVERYTHING, TrainingControl.ACTION_EVERYTHING_YES)
    }

    private companion object {
        /** The time one delete call of the server takes on the hand-driven clock. */
        const val SERVER_MS: Long = 3_000L
    }
}
