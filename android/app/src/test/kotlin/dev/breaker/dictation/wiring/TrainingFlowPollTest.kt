package dev.breaker.dictation.wiring

import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The status check of a job that is queued or running while the training page is open. The check is queued on the
 * delayed port at the interval; a check that finds the job waiting asks again at the next interval; a check stops
 * when the job ends, when the page is left, and when the screens close. No check is queued on the recording page.
 */
class TrainingFlowPollTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rig(): TrainingFlowRig = TrainingFlowRig(tmp.root)

    /** A rig with a saved job that runs, opened: the first check has run and the next one is queued. */
    private fun openedWithRunningJob(): TrainingFlowRig {
        val r = rig()
        r.server.status = TrainingResult.Ok(JobStatus.Running)
        r.saveJob("job-1")
        r.flow.open()
        r.settle()
        return r
    }

    private fun statusAsks(r: TrainingFlowRig): Int = r.server.calls.count { it == "status" }

    @Test
    fun `a running job has its next check queued at the interval`() {
        val r = openedWithRunningJob()
        assertEquals("app: the first check is not queued at the interval", listOf(TrainingPollClock.INTERVAL_MS), r.delayed.delays)
        assertEquals("app: the job is not asked once when the page opens", 1, statusAsks(r))
        assertEquals("app: a running job did not show running", TrainingControl.STEP_RUNNING, r.train().step)
    }

    @Test
    fun `each due check asks the job again and queues the next check while the job runs`() {
        val r = openedWithRunningJob()
        r.tick()
        r.tick()
        assertEquals("app: the due checks did not each ask the job once", 3, statusAsks(r))
        assertEquals("app: the checks did not queue one each", 3, r.delayed.delays.size)
        assertEquals("app: a running job did not keep showing running", TrainingControl.STEP_RUNNING, r.train().step)
    }

    @Test
    fun `a check that finds the job queued keeps checking and shows queued`() {
        val r = rig()
        r.server.status = TrainingResult.Ok(JobStatus.Queued)
        r.saveJob("job-1")
        r.flow.open()
        r.settle()
        r.tick()
        assertEquals("app: a queued job is not checked again", 2, statusAsks(r))
        assertEquals("app: a queued job did not show queued", TrainingControl.STEP_QUEUED, r.train().step)
    }

    @Test
    fun `a job that ends stops the checks and shows its result`() {
        val r = openedWithRunningJob()
        r.server.status = TrainingResult.Ok(JobStatus.Failed(JobFailure.TRAINING_ERROR))
        r.tick()
        assertEquals("app: the ended job did not show training failed", TrainingControl.FAIL_TRAINING_FAILED, r.train().failure)
        assertEquals("app: a check is queued after the job ends", 0, r.delayed.live)
        r.tick()
        assertEquals("app: the job is asked again after it ends", 2, statusAsks(r))
    }

    @Test
    fun `leaving the training page takes the queued check back`() {
        val r = openedWithRunningJob()
        assertEquals("app: the back control did not leave the training page", true, r.flow.back())
        r.settle()
        assertEquals("app: a check stays queued after the page is left", 0, r.delayed.live)
        r.tick()
        assertEquals("app: the job is asked after the page is left", 1, statusAsks(r))
    }

    @Test
    fun `closing the screens takes the queued check back`() {
        val r = openedWithRunningJob()
        r.flow.closed()
        assertEquals("app: a check stayed queued after the screens closed", 0, r.delayed.live)
    }

    @Test
    fun `the recording page with no saved job queues no check and asks no status`() {
        val r = rig()
        r.flow.open()
        r.settle()
        assertEquals("app: a check is queued on the recording page", emptyList<Long>(), r.delayed.delays)
        assertEquals("app: the job is asked with no job saved", 0, statusAsks(r))
    }

    @Test
    fun `a job that finishes shows done by itself and installs its model with no tap`() {
        val r = openedWithRunningJob()
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.tick()
        assertEquals("app: no training page showed done after the job finished", true, r.control.trains.any { it.step == TrainingControl.STEP_DONE })
        assertEquals("app: the page did not end on installed", TrainingControl.STEP_INSTALLED, r.train().step)
        assertEquals("app: the model install count differs from the expected count", 1, r.installed.size)
        assertEquals("app: a check is queued after the job finished", 0, r.delayed.live)
    }

    @Test
    fun `pausing the screens takes the queued check back and no check runs while they are paused`() {
        val r = openedWithRunningJob()
        r.flow.paused()
        r.settle()
        assertEquals("app: a check stayed queued after the screens paused", 0, r.delayed.live)
        val asks: Int = statusAsks(r)
        r.tick()
        assertEquals("app: the job is asked while the screens are paused", asks, statusAsks(r))
    }

    @Test
    fun `a check answered after the pause queues no next check`() {
        val r = openedWithRunningJob()
        r.delayed.fire()
        r.flow.paused()
        r.settle()
        assertEquals("app: a check answered after the pause queued the next check", 0, r.delayed.live)
        val asks: Int = statusAsks(r)
        r.tick()
        assertEquals("app: the job is asked after an answer that comes in during the pause", asks, statusAsks(r))
    }

    @Test
    fun `resuming a running job asks it once and queues the next check`() {
        val r = openedWithRunningJob()
        r.flow.paused()
        r.settle()
        val asks: Int = statusAsks(r)
        r.flow.resumed()
        r.settle()
        assertEquals("app: resuming did not ask the job once", asks + 1, statusAsks(r))
        assertEquals("app: resuming did not queue the next check", 1, r.delayed.live)
        assertEquals("app: a running job did not show running after resume", TrainingControl.STEP_RUNNING, r.train().step)
    }

    @Test
    fun `resuming with no job waiting asks nothing and queues nothing`() {
        val r = rig()
        r.flow.paused()
        r.flow.resumed()
        r.settle()
        assertEquals("app: resuming without a waiting job asked the job", 0, statusAsks(r))
        assertEquals("app: resuming without a waiting job queued a check", 0, r.delayed.live)
    }

    @Test
    fun `resuming after the training page is left asks nothing`() {
        val r = openedWithRunningJob()
        r.flow.back()
        r.flow.paused()
        r.settle()
        val asks: Int = statusAsks(r)
        r.flow.resumed()
        r.settle()
        assertEquals("app: resuming after the training page is left asked the job", asks, statusAsks(r))
        assertEquals("app: resuming after the training page is left queued a check", 0, r.delayed.live)
    }

    @Test
    fun `resuming while a check is in flight adds no second ask`() {
        val r = openedWithRunningJob()
        r.delayed.fire()
        val asks: Int = statusAsks(r)
        r.flow.paused()
        r.flow.resumed()
        assertEquals("app: resuming while a check is in flight asked the job before the answer", asks, statusAsks(r))
        r.settle()
        assertEquals("app: resuming while a check is in flight did not ask the job once", asks + 1, statusAsks(r))
    }

    @Test
    fun `the lifecycle hooks are registered once and only the owning activity reaches the screens`() {
        val owner = Any()
        val other = Any()
        val registered = ArrayList<Any>()
        val unregistered = ArrayList<Any>()
        var pauses = 0
        trainingLifecycleHooks(owner, { registered.add(it) }, { unregistered.add(it) }, { pauses++ }, { })
        assertEquals("app: the lifecycle hooks are registered exactly once", 1, registered.size)
        assertEquals("app: the lifecycle hooks stay registered until destroy", 0, unregistered.size)
        routeToOwner(owner, other) { pauses++ }
        assertEquals("app: another activity reached the training screens", 0, pauses)
        routeToOwner(owner, owner) { pauses++ }
        assertEquals("app: the owning activity did not reach the training screens", 1, pauses)
    }
}
