package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.stt.ondevice.UserKeywordReason
import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The training page of the flow over the fakes of [TrainingFlowRig]: a saved job checked when the screens open, the job's poll,
 * the fetch and install of a finished model, the standard and everything confirmations, and the busy rule that a server
 * call in flight draws the last counts and reads no store. The start of a training run is in TrainingFlowStartTest.
 */
class TrainingFlowTrainTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    /** A rig with a saved job, opened: the check of the job has run and the page shows its answer. */
    private fun openedWithJob(status: TrainingResult<JobStatus>): TrainingFlowRig {
        val r = rig()
        r.saveJob("job-1")
        r.server.status = status
        r.flow.open()
        r.settle()
        return r
    }

    @Test
    fun `opening with a saved job shows the checking step, asks the server once, then shows the running step`() {
        val r = rig()
        r.saveJob("job-1")
        r.flow.open()
        r.take.runAll()
        r.main.drain()
        assertEquals("app: the checking step did not show first", TrainingControl.STEP_CHECKING_EARLIER, r.train().step)
        assertEquals("app: the job was asked before the checking step showed", emptyList<String>(), r.server.calls)
        assertEquals("app: the job check was not put on the server worker", 1, r.io.pending)
        r.io.runAll()
        r.main.drain()
        r.settle()
        assertEquals("app: the job was not asked exactly once", listOf("status"), r.server.calls)
        assertEquals("app: a running job did not show running", TrainingControl.STEP_RUNNING, r.train().step)
        assertEquals("app: a running job shows a failure", TrainingControl.FAIL_NONE, r.train().failure)
    }

    @Test
    fun `a queued job shows queued`() {
        val r = openedWithJob(TrainingResult.Ok(JobStatus.Queued))
        assertEquals("app: a queued job did not show queued", TrainingControl.STEP_QUEUED, r.train().step)
        assertEquals(TrainingControl.FAIL_NONE, r.train().failure)
    }

    @Test
    fun `a job check that cannot reach the server shows try later`() {
        val r = openedWithJob(TrainingResult.Network)
        assertEquals("app: a failed check did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: a failed check did not show try later", TrainingControl.FAIL_TRY_LATER, r.train().failure)
    }

    @Test
    fun `a job check with the session refused shows not signed in`() {
        val r = openedWithJob(TrainingResult.NotSignedIn)
        assertEquals("app: a refused session did not show not signed in", TrainingControl.FAIL_NOT_SIGNED_IN, r.train().failure)
    }

    @Test
    fun `a job that failed for too few samples shows needs more`() {
        val r = openedWithJob(TrainingResult.Ok(JobStatus.Failed(JobFailure.TOO_FEW_SAMPLES)))
        assertEquals("app: a job with too few samples did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: a job with too few samples did not show needs more", TrainingControl.FAIL_NEEDS_MORE, r.train().failure)
    }

    @Test
    fun `a job that failed in training shows training failed`() {
        val r = openedWithJob(TrainingResult.Ok(JobStatus.Failed(JobFailure.TRAINING_ERROR)))
        assertEquals("app: a failed job did not show training failed", TrainingControl.FAIL_TRAINING_FAILED, r.train().failure)
        assertEquals("app: a failed job did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `a finished job is fetched and installed, and the page shows installed after the done and installing steps`() {
        val r = rig()
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.flow.open()
        r.settle()
        assertEquals("app: the server was not asked for the status then the model", listOf("status", "download"), r.server.calls)
        assertEquals("app: the model was not installed once", 1, r.installed.size)
        assertEquals("app: the installed model is not the wake phrase", PhraseKind.WAKE, r.installed[0].kind)
        assertEquals("app: the installed model does not carry the sample count", 10, r.installed[0].samplesUsed)
        val steps: List<Int> = r.control.trains.map { it.step }
        val done = steps.indexOf(TrainingControl.STEP_DONE)
        val installing = steps.indexOf(TrainingControl.STEP_INSTALLING)
        assertTrue("app: the done step did not show before the installing step", done >= 0 && done < installing)
        assertEquals("app: the page did not end on installed", TrainingControl.STEP_INSTALLED, steps.last())
        assertEquals("app: installed shows a failure", TrainingControl.FAIL_NONE, r.train().failure)
    }

    @Test
    fun `a model the install refuses shows not turned on and the page is idle`() {
        val r = rig()
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.installAnswer = UserModelInstallResult.Refused(UserKeywordReason.DIGEST_MISMATCH)
        r.flow.open()
        r.settle()
        assertEquals("app: a refused install did not show not turned on", TrainingControl.FAIL_NOT_TURNED_ON, r.train().failure)
        assertEquals("app: a refused install did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `an install that is busy or fails shows not turned on`() {
        for (answer in listOf(UserModelInstallResult.Busy, UserModelInstallResult.Failed(null))) {
            val r = rig()
            r.saveJob("job-1")
            r.server.status = TrainingResult.Ok(JobStatus.Done)
            r.server.download = TrainingResult.Ok(fakeModelReply())
            r.installAnswer = answer
            r.flow.open()
            r.settle()
            assertEquals("app: install answer $answer did not show not turned on", TrainingControl.FAIL_NOT_TURNED_ON, r.train().failure)
        }
    }

    @Test
    fun `a downloaded model that fails its digest check is refused and not installed`() {
        val r = rig()
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(ModelReply("0".repeat(64), 16L, 10, ByteArray(16) { 1.toByte() }))
        r.flow.open()
        r.settle()
        assertEquals("app: a model with a wrong digest was installed", emptyList<Any>(), r.installed)
        assertEquals("app: a refused model did not show model refused", TrainingControl.FAIL_MODEL_REFUSED, r.train().failure)
        assertEquals("app: a refused model did not return to idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `a model download that cannot reach the server shows try later and a too large model shows model refused`() {
        val network = rig()
        network.saveJob("job-1")
        network.server.status = TrainingResult.Ok(JobStatus.Done)
        network.server.download = TrainingResult.Network
        network.flow.open()
        network.settle()
        assertEquals("app: a download with no reply did not show try later", TrainingControl.FAIL_TRY_LATER, network.train().failure)

        val large = rig()
        large.saveJob("job-1")
        large.server.status = TrainingResult.Ok(JobStatus.Done)
        large.server.download = TrainingResult.TooLarge
        large.flow.open()
        large.settle()
        assertEquals("app: a download too large did not show model refused", TrainingControl.FAIL_MODEL_REFUSED, large.train().failure)
    }

    @Test
    fun `a standard confirmation opens, cancel closes it and keeps the model, and yes puts the standard phrases back`() {
        val r = rig()
        r.toTrainingPage()
        r.flow.onAction(TrainingControl.ACTION_STANDARD)
        r.settle()
        assertEquals("app: use the standard phrases did not open its confirmation", TrainingControl.CONFIRM_STANDARD, r.train().confirm)
        r.flow.onAction(TrainingControl.ACTION_CANCEL)
        r.settle()
        assertEquals("app: cancel left the confirmation open", TrainingControl.CONFIRM_NONE, r.train().confirm)
        assertEquals("app: cancel removed the model", 0, r.slot.removals)
        r.flow.onAction(TrainingControl.ACTION_STANDARD)
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.settle()
        assertEquals("app: yes did not remove the model once", 1, r.slot.removals)
        assertEquals("app: yes left the confirmation open", TrainingControl.CONFIRM_NONE, r.train().confirm)
        assertEquals("app: the standard phrases shows a failure", TrainingControl.FAIL_NONE, r.train().failure)
        assertEquals("app: the standard phrases is not idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `a standard removal that fails shows not turned on`() {
        val r = rig()
        r.toTrainingPage()
        r.slot.removed = false
        r.flow.onAction(TrainingControl.ACTION_STANDARD)
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.settle()
        assertEquals("app: a failed removal did not show not turned on", TrainingControl.FAIL_NOT_TURNED_ON, r.train().failure)
    }

    @Test
    fun `an everything confirmation opens, cancel closes it, and yes deletes both places and the model`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 2)
        r.toTrainingPage()
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.settle()
        assertEquals("app: delete everything did not open its confirmation", TrainingControl.CONFIRM_EVERYTHING, r.train().confirm)
        r.flow.onAction(TrainingControl.ACTION_CANCEL)
        r.settle()
        assertEquals("app: cancel left the everything confirmation open", TrainingControl.CONFIRM_NONE, r.train().confirm)
        assertEquals("app: cancel asked the server", emptyList<String>(), r.server.calls)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        r.settle()
        assertEquals("app: delete everything did not call both server deletes", listOf("delete samples", "delete model"), r.server.calls)
        assertEquals("app: delete everything did not remove the model once", 1, r.slot.removals)
        assertEquals("app: delete everything left a failure", TrainingControl.FAIL_NONE, r.train().failure)
        assertEquals("app: delete everything left the confirmation open", TrainingControl.CONFIRM_NONE, r.train().confirm)
        assertEquals("app: a recording survived delete everything", emptyList<String>(), checkNotNull(r.wiring.session()).store.list(PhraseKind.WAKE))
    }

    @Test
    fun `delete everything with the server delete refused shows delete pending`() {
        val r = rig()
        r.toTrainingPage()
        r.server.deleteSamples = TrainingResult.Refused
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        r.settle()
        assertEquals("app: a refused server delete did not show delete pending", TrainingControl.FAIL_DELETE_PENDING, r.train().failure)
    }

    @Test
    fun `delete everything with the model not removed shows this phone`() {
        val r = rig()
        r.toTrainingPage()
        r.slot.removed = false
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        r.settle()
        assertEquals("app: a model not removed did not show this phone", TrainingControl.FAIL_THIS_PHONE, r.train().failure)
    }

    @Test
    fun `while a job check is in flight the page draws the last counts and reads no store`() {
        val r = rig()
        r.saveJob("job-1")
        r.flow.open()
        r.take.runAll()
        r.main.drain()
        assertEquals("app: the job check is not in flight", 1, r.io.pending)
        val readsBefore: Int = r.usingCalls
        r.flow.onAction(TrainingControl.ACTION_STANDARD)
        assertEquals("app: a page change during the job check submitted a store read", 0, r.take.pending)
        r.take.runAll()
        r.main.drain()
        assertEquals("app: a page change during the job check read the store", readsBefore, r.usingCalls)
        r.io.runAll()
        r.main.drain()
        r.take.runAll()
        assertTrue("app: the store was not read again after the job check settled", r.usingCalls > readsBefore)
    }

    @Test
    fun `while the delete everything server call is in flight the page reads no store`() {
        val r = rig()
        r.seed(PhraseKind.WAKE, 1)
        r.toTrainingPage()
        var readsBefore = -1
        var readsDuring = -1
        r.server.duringDeleteSamples = {
            readsBefore = r.usingCalls
            r.flow.onAction(TrainingControl.ACTION_CANCEL)
            r.take.runAll()
            readsDuring = r.usingCalls
        }
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        r.settle()
        assertTrue("app: the page change inside the delete call did not run", readsDuring >= 0)
        assertEquals("app: the page read the store while the delete everything server call was in flight", readsBefore, readsDuring)
    }
}
