package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The training page while a worker or the line is slow, or a call breaks off: a question is drawn before any worker
 * runs, a count read that comes late never brings back the step before it, a job call that throws ends its step, a
 * model that is being fetched is not called done, a lost check keeps a running job, and leaving during a call comes back
 * to its step. The deletes that break off are in TrainingFlowBrokenDeleteTest. Real files in a temporary folder; no thread and no real wait.
 */
class TrainingFlowSlowLineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The idle training page with two wake recordings and a trained model. */
    private fun idlePage(): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.newFolder())
        r.seed(PhraseKind.WAKE, 2)
        r.trained = true
        r.toTrainingPage()
        return r
    }

    /** The training page opened on a saved job whose first check has answered [status]. */
    private fun openedWithJob(status: JobStatus): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.newFolder())
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(status)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.flow.open()
        r.settle()
        return r
    }

    private fun asks(r: TrainingFlowRig): Int = r.server.calls.count { it == "status" }

    @Test
    fun `each question and its cancel are drawn while the take worker has not run`() {
        val questions = listOf(
            TrainingControl.ACTION_AGAIN to TrainingControl.CONFIRM_AGAIN,
            TrainingControl.ACTION_STANDARD to TrainingControl.CONFIRM_STANDARD,
            TrainingControl.ACTION_EVERYTHING to TrainingControl.CONFIRM_EVERYTHING,
        )
        val r = idlePage()
        for ((ask, question) in questions) {
            r.flow.onAction(ask)
            r.main.drain()
            assertEquals("app: $ask waits for a worker before its question is drawn", question, r.train().confirm)
            r.flow.onAction(TrainingControl.ACTION_CANCEL)
            r.main.drain()
            assertEquals("app: cancel after $ask waits for a worker", TrainingControl.CONFIRM_NONE, r.train().confirm)
            assertEquals("app: a question lost the counts of the page", 2, r.train().wakeStored)
        }
    }

    @Test
    fun `a count read queued before the confirm does not draw the step before it over the deleting one`() {
        val r = idlePage()
        r.flow.onAction(TrainingControl.ACTION_NEXT)
        assertEquals("app: no count read waits, so the order under test is not made", 1, r.take.pending)
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.main.drain()
        r.take.runAll()
        r.main.drain()
        assertEquals("app: the server delete is not waiting", 1, r.io.pending)
        assertEquals("app: a late count read drew the page before the delete", TrainingControl.STEP_DELETING, r.train().step)
        r.settle()
    }

    @Test
    fun `a start and a check that throw end their step with the try later line`() {
        val r = TrainingFlowRig(tmp.newFolder())
        val shown: MutableList<Pair<Int, Int>> = ArrayList()
        var broken = false
        val wiring = TrainingWiring(
            filesDir = tmp.newFolder(),
            accountId = { if (broken) error("the account could not be read") else TrainingFlowRig.ACCOUNT },
            server = r.server,
            mic = r.sampleMic,
            io = r.io,
            install = UserModelInstall(r.take, r.slot, {}, {}, { false }),
        )
        val calls = TrainingFlowInstall(wiring, r.main, r.io, { _, _ -> }, { _, _ -> }, { step, failure -> shown.add(step to failure) })
        broken = true
        calls.start()
        calls.poll()
        r.settle()
        val answer: Pair<Int, Int> = TrainingControl.STEP_IDLE to TrainingControl.FAIL_TRY_LATER
        assertEquals("app: a start or a check that throws gives no answer", listOf(answer, answer), shown)
    }

    @Test
    fun `while the model is fetched the page shows the getting step and not done`() {
        val r = TrainingFlowRig(tmp.newFolder())
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        var during = -1
        r.server.duringDownload = { r.main.drain(); during = r.train().step }
        r.flow.open()
        r.settle()
        assertEquals("app: the page calls the training done while its model is fetched", TrainingControl.STEP_INSTALLING, during)
        assertEquals("app: the page did not end on installed", TrainingControl.STEP_INSTALLED, r.train().step)
    }

    @Test
    fun `a lost check of a running job keeps its step, tells the failure and asks again`() {
        val r = openedWithJob(JobStatus.Running)
        r.server.status = TrainingResult.Network
        r.tick()
        assertEquals("app: one lost check ended the watching of a running job", TrainingControl.STEP_RUNNING, r.train().step)
        assertEquals("app: the lost check is not told", TrainingControl.FAIL_TRY_LATER, r.train().failure)
        r.server.status = TrainingResult.Ok(JobStatus.Running)
        val before: Int = asks(r)
        r.tick()
        assertEquals("app: the job is not asked again after a lost check", before + 1, asks(r))
        assertEquals("app: a good answer left the failure line", TrainingControl.FAIL_NONE, r.train().failure)
    }

    @Test
    fun `leaving while the recordings are sent closes the screens, and coming back shows the sending step`() {
        val r = TrainingFlowRig(tmp.newFolder())
        r.seed(PhraseKind.WAKE, 10)
        r.seed(PhraseKind.SEND, 10)
        r.toTrainingPage()
        r.flow.onAction(TrainingControl.ACTION_START)
        r.main.drain()
        val records: Int = r.control.records.size
        assertFalse("app: back during the sending opened a recording page whose controls do nothing", r.flow.back())
        r.flow.closed()
        r.flow.open()
        r.main.drain()
        assertEquals("app: a recording page came up during the sending", records, r.control.records.size)
        assertEquals("app: coming back does not show the sending step", TrainingControl.STEP_UPLOADING, r.train().step)
        r.settle()
    }

    @Test
    fun `done recording over a running job goes back to that job and offers no new start`() {
        val r = openedWithJob(JobStatus.Running)
        assertTrue("app: back between two checks did not open the recording page", r.flow.back())
        r.settle()
        val before: Int = asks(r)
        r.toTrainingPage()
        assertEquals("app: the running job is hidden behind the idle page", TrainingControl.STEP_RUNNING, r.train().step)
        assertEquals("app: the running job is not asked once", before + 1, asks(r))
    }

    @Test
    fun `the standard phrases stay after the screens are opened again`() {
        val r = openedWithJob(JobStatus.Done)
        assertEquals("app: the finished job is not installed once", 1, r.installed.size)
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.settle()
        r.flow.closed()
        r.flow.open()
        r.settle()
        assertEquals("app: opening the screens again installed the trained phrases again", 1, r.installed.size)
    }
}
