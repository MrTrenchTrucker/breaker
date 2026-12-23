package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Train again over the fakes of [TrainingFlowRig]: the confirmation, the cancel, the one delete-everything call that
 * lands on the recording page at phrase one with zero counts, a failed delete that stays on the training page, the
 * second confirm that is ignored while the delete runs, and the taps after a success.
 */
class TrainingFlowAgainTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    /** A rig with two wake recordings and a finished job, opened: the training page shows the installed step. */
    private fun installed(): TrainingFlowRig {
        val r = rig()
        r.seed(PhraseKind.WAKE, 2)
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.flow.open()
        r.settle()
        return r
    }

    /** The same ports as [r], with a model bridge that answers busy, as while a take runs. The flow shares the rig's folder and server. */
    private fun busyFlow(r: TrainingFlowRig): TrainingFlow {
        val install = UserModelInstall(r.take, r.slot, {}, {}, { true })
        val wiring = TrainingWiring(
            filesDir = tmp.root,
            accountId = { TrainingFlowRig.ACCOUNT },
            server = r.server,
            mic = r.sampleMic,
            io = r.io,
            install = install,
        )
        return TrainingFlow(
            wiring = wiring,
            control = r.control,
            mic = r.mic,
            main = r.main,
            work = r.take,
            io = r.io,
            delayed = r.delayed,
            plainHttp = { false },
            installModel = { model, done ->
                r.installed.add(model)
                done(UserModelInstallResult.Installed(false))
            },
            usingTrained = { false },
        )
    }

    private fun wakeStored(r: TrainingFlowRig): Int = checkNotNull(r.wiring.session()).store.list(PhraseKind.WAKE).size

    @Test
    fun `from installed, train again opens its confirmation and deletes nothing`() {
        val r = installed()
        val calls: List<String> = r.server.calls.toList()
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.settle()
        assertEquals("app: train again did not open its confirmation", TrainingControl.CONFIRM_AGAIN, r.train().confirm)
        assertEquals("app: opening train again changed the step", TrainingControl.STEP_INSTALLED, r.train().step)
        assertEquals("app: opening train again called the server", calls, r.server.calls)
        assertEquals("app: opening train again removed the model", 0, r.slot.removals)
        assertEquals("app: opening train again deleted a recording", 2, wakeStored(r))
    }

    @Test
    fun `cancel after train again leaves the store, the server and the model untouched and the step unchanged`() {
        val r = installed()
        val calls: List<String> = r.server.calls.toList()
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.flow.onAction(TrainingControl.ACTION_CANCEL)
        r.settle()
        assertEquals("app: cancel left the confirmation open", TrainingControl.CONFIRM_NONE, r.train().confirm)
        assertEquals("app: cancel called the server", calls, r.server.calls)
        assertEquals("app: cancel removed the model", 0, r.slot.removals)
        assertEquals("app: cancel deleted a recording", 2, wakeStored(r))
        assertEquals("app: cancel changed the step", TrainingControl.STEP_INSTALLED, r.train().step)
        assertEquals("app: cancel showed a failure", TrainingControl.FAIL_NONE, r.train().failure)
    }

    @Test
    fun `confirmed train again deletes everything once and lands on the recording page at phrase one with zero counts`() {
        val r = installed()
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.settle()
        val trains: Int = r.control.trains.size
        val records: Int = r.control.records.size
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.settle()
        assertEquals("app: train again did not remove the model once", 1, r.slot.removals)
        assertEquals("app: train again did not delete the server samples once", 1, r.server.calls.count { it == "delete samples" })
        assertEquals("app: train again did not delete the server model once", 1, r.server.calls.count { it == "delete model" })
        assertTrue("app: a training page at idle drawn after the confirmation", r.control.trains.drop(trains).none { it.step == TrainingControl.STEP_IDLE })
        assertTrue("app: the recording page did not draw after the confirmation", r.control.records.size > records)
        val page: TrainingControl.RecordFacts = r.record()
        assertEquals("app: the recording page did not show phrase one", 1, page.phrase)
        assertEquals("app: the recording page did not show zero stored", 0, page.stored)
        assertEquals("app: the recording page shows a note", TrainingControl.NOTE_NONE, page.note)
        assertEquals("app: the recording page shows a take running", false, page.recording)
        assertEquals("app: the recording page shows a kept take", false, page.kept)
        assertEquals("app: a recording survived train again", 0, wakeStored(r))
    }

    @Test
    fun `train again with the server delete refused shows delete pending on the training page at done and draws no recording page`() {
        val r = installed()
        r.server.deleteSamples = TrainingResult.Refused
        val trains: Int = r.control.trains.size
        val records: Int = r.control.records.size
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.settle()
        assertEquals("app: a refused server delete did not show delete pending", TrainingControl.FAIL_DELETE_PENDING, r.train().failure)
        assertEquals("app: a failed delete from installed did not settle on done", TrainingControl.STEP_DONE, r.train().step)
        assertTrue("app: a failed delete drew no training page", r.control.trains.size > trains)
        assertEquals("app: a failed delete drew a recording page", records, r.control.records.size)
    }

    @Test
    fun `train again with the model busy shows not turned on at done, deletes the server data once and removes no model`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 2)
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        val flow: TrainingFlow = busyFlow(r)
        flow.open()
        r.settle()
        assertEquals("app: the flow with a busy model did not reach installed", TrainingControl.STEP_INSTALLED, r.train().step)
        flow.onAction(TrainingControl.ACTION_AGAIN)
        flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.settle()
        assertEquals("app: a busy model did not show not turned on", TrainingControl.FAIL_NOT_TURNED_ON, r.train().failure)
        assertEquals("app: a busy model did not settle on done", TrainingControl.STEP_DONE, r.train().step)
        assertEquals("app: a busy model removed the installed model", 0, r.slot.removals)
        assertEquals("app: a busy model did not let the server samples delete run once", 1, r.server.calls.count { it == "delete samples" })
    }

    @Test
    fun `train again from idle with a trained model and a refused server delete stays idle and shows delete pending`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 2)
        r.trained = true
        r.toTrainingPage()
        r.server.deleteSamples = TrainingResult.Refused
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.settle()
        assertEquals("app: a failed delete from idle did not show delete pending", TrainingControl.FAIL_DELETE_PENDING, r.train().failure)
        assertEquals("app: a failed delete from idle did not stay idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `a second train again confirm while the delete runs is ignored and sends one delete`() {
        val r = installed()
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        assertEquals("app: the confirm did not queue the delete on the take worker", 1, r.take.pending)
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        assertEquals("app: a second confirm queued another delete", 1, r.take.pending)
        r.settle()
        assertEquals("app: two confirms removed the model more than once", 1, r.slot.removals)
        assertEquals("app: two confirms sent the samples delete more than once", 1, r.server.calls.count { it == "delete samples" })
        assertEquals("app: two confirms sent the model delete more than once", 1, r.server.calls.count { it == "delete model" })
    }

    @Test
    fun `after a train again success next is not offered and a take can start`() {
        val r = installed()
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.settle()
        assertTrue("app: no recording page drawn after train again", r.control.records.isNotEmpty())
        assertEquals("app: next offered with no recordings", false, r.record().canNext)
        r.flow.micTap()
        r.settle()
        assertEquals("app: a mic tap after train again did not start a take", 1, r.capture.starts)
        assertEquals("app: the recording page after a mic tap does not show a take running", true, r.record().recording)
    }

    @Test
    fun `delete everything ends on the training page at idle`() {
        val r = installed()
        val records: Int = r.control.records.size
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        r.settle()
        assertEquals("app: delete everything did not end on the idle step", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: delete everything showed a failure", TrainingControl.FAIL_NONE, r.train().failure)
        assertEquals("app: delete everything drew a recording page", records, r.control.records.size)
    }
}
