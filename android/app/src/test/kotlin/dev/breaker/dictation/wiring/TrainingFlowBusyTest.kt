package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The taps the flow ignores while a server call is in flight (serverBusy): the mic, next, start, delete last, standard yes
 * and delete everything. Each one queues no work, draws no page and removes no recording until the call settles. Once it
 * has settled the same taps work. The upload fails on purpose, so the samples stay in the store (a successful start
 * deletes the samples it uploads).
 */
class TrainingFlowBusyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    private fun stored(r: TrainingFlowRig, kind: PhraseKind): Int = checkNotNull(r.wiring.session()).store.list(kind).size

    /** The training page with ten wake and ten send samples, and a start whose upload is in flight: the io call has not run. */
    private fun startInFlight(): TrainingFlowRig {
        val r = rig()
        r.seed(PhraseKind.WAKE, 10)
        r.seed(PhraseKind.SEND, 10)
        r.flow.open()
        r.settle()
        r.toTrainingPage()
        r.server.upload = TrainingResult.Network
        r.flow.onAction(TrainingControl.ACTION_START)
        r.main.drain()
        assertEquals("app: the start is not in flight on the server worker", 1, r.io.pending)
        assertEquals("app: the start did not show the uploading step", TrainingControl.STEP_UPLOADING, r.train().step)
        return r
    }

    @Test
    fun `a mic tap while the upload is in flight starts no take`() {
        val r = startInFlight()
        val trains = r.control.trains.size
        r.flow.micTap()
        assertEquals("app: a mic tap during a server call queued work on the take worker", 0, r.take.pending)
        r.take.runAll()
        r.main.drain()
        assertEquals("app: a mic tap during a server call began the source", 0, r.capture.starts)
        assertEquals("app: a mic tap during a server call pushed the mic", emptyList<TileState>(), r.mic.states)
        assertEquals("app: a mic tap during a server call drew a page", trains, r.control.trains.size)
    }

    @Test
    fun `next while the upload is in flight changes no page`() {
        val r = startInFlight()
        val trains = r.control.trains.size
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        assertEquals("app: next during a server call drew a page", 0, r.main.pending)
        r.main.drain()
        assertEquals("app: next during a server call drew a training page", trains, r.control.trains.size)
        assertEquals("app: next during a server call changed the step", TrainingControl.STEP_UPLOADING, r.train().step)
    }

    @Test
    fun `delete last while the upload is in flight removes no recording`() {
        val r = startInFlight()
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        assertEquals("app: delete last during a server call queued work on the take worker", 0, r.take.pending)
        r.take.runAll()
        assertEquals("app: delete last during a server call removed a send recording", 10, stored(r, PhraseKind.SEND))
        assertEquals("app: delete last during a server call removed a wake recording", 10, stored(r, PhraseKind.WAKE))
    }

    @Test
    fun `after the upload settles the same taps work`() {
        val r = startInFlight()
        r.settle()
        assertEquals("app: the failed upload did not show its failure", TrainingControl.FAIL_TRY_LATER, r.train().failure)
        r.flow.onAction(TrainingControl.ACTION_DELETE_LAST)
        r.settle()
        assertEquals("app: delete last after the upload did not remove one send recording", 9, stored(r, PhraseKind.SEND))
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        r.settle()
        assertEquals("app: next after the upload did not clear the failure", TrainingControl.FAIL_NONE, r.train().failure)
        assertEquals("app: next after the upload did not go to the idle step", TrainingControl.STEP_IDLE, r.train().step)
        r.flow.micTap()
        r.settle()
        assertEquals("app: a mic tap after the upload did not start a take", 1, r.capture.starts)
    }

    @Test
    fun `a second start while the upload is in flight is ignored, so only one upload reaches the server`() {
        val r = startInFlight()
        r.flow.onAction(TrainingControl.ACTION_START)
        assertEquals("app: a second start during a server call queued another server call", 1, r.io.pending)
        assertEquals("app: a second start during a server call drew a page", 0, r.main.pending)
        r.settle()
        assertEquals("app: two starts sent two uploads", 1, r.server.calls.count { it == "upload" })
        assertEquals("app: a second start reached the job start", 0, r.server.calls.count { it == "start" })
    }

    @Test
    fun `start while a delete everything call is in flight is ignored and sends no upload`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 10)
        r.seed(PhraseKind.SEND, 10)
        r.flow.open()
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        assertEquals("app: delete everything did not queue its work on the take worker", 1, r.take.pending)
        r.main.drain()
        r.take.runAll()
        assertEquals("app: the delete everything call is not in flight on the server worker", 1, r.io.pending)
        r.flow.onAction(TrainingControl.ACTION_START)
        assertEquals("app: a start during a delete everything call queued a server call", 1, r.io.pending)
        assertEquals("app: a start during a delete everything call drew a page", 0, r.main.pending)
        r.settle()
        assertEquals("app: a start during a delete everything call sent an upload", 0, r.server.calls.count { it == "upload" })
    }

    @Test
    fun `delete everything while the upload is in flight is ignored, and works once the upload settles`() {
        val r = startInFlight()
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        assertEquals("app: delete everything during a server call queued work on the take worker", 0, r.take.pending)
        r.take.runAll()
        assertEquals("app: only the upload that was already in flight is pending on the model worker", 1, r.io.pending)
        r.settle()
        assertEquals("app: delete everything during a server call reached the server", 0, r.server.calls.count { it.startsWith("delete") })
        assertEquals("app: delete everything during a server call removed wake recordings", 10, stored(r, PhraseKind.WAKE))
        assertEquals("app: delete everything during a server call removed send recordings", 10, stored(r, PhraseKind.SEND))
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        r.settle()
        assertTrue("app: delete everything after the upload did not reach the server", r.server.calls.contains("delete samples"))
        assertEquals("app: delete everything after the upload left wake recordings", 0, stored(r, PhraseKind.WAKE))
        assertEquals("app: delete everything after the upload left send recordings", 0, stored(r, PhraseKind.SEND))
    }

    @Test
    fun `standard yes while the upload is in flight removes no installed model, and works once the upload settles`() {
        val r = startInFlight()
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        assertEquals("app: standard yes during a server call queued work on the take worker", 0, r.take.pending)
        r.take.runAll()
        assertEquals("app: standard yes during a server call removed the installed model", 0, r.slot.removals)
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.take.runAll()
        assertEquals("app: standard yes after the upload did not remove the installed model", 1, r.slot.removals)
    }
}
