package dev.breaker.dictation.wiring

import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A running job on a line that is lost, and screens that are left while a check runs: lost checks in a row give the page
 * its controls back, closed screens ask nothing until they open again, and an open beside a check adds no second one.
 * Real files in a temporary folder; no thread and no real wait.
 */
class TrainingFlowLostLineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The training page opened on a saved job that runs, with its next check queued. */
    private fun runningJob(): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.newFolder())
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Running)
        r.flow.open()
        r.settle()
        assertEquals("app: the job under test does not run", TrainingControl.STEP_RUNNING, r.train().step)
        return r
    }

    private fun asks(r: TrainingFlowRig): Int = r.server.calls.count { it == "status" }

    @Test
    fun `lost checks in a row end the asking and give the controls back`() {
        val r = runningJob()
        r.server.status = TrainingResult.Network
        repeat(TrainingPollClock.LOST_CHECKS - 1) {
            r.tick()
            assertEquals("app: an early lost check ended the watching of the job", TrainingControl.STEP_RUNNING, r.train().step)
        }
        r.tick()
        assertEquals("app: the page keeps a step without controls on a dead line", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: the dead line is not told", TrainingControl.FAIL_TRY_LATER, r.train().failure)
        assertEquals("app: a check stays queued on a dead line", 0, r.delayed.live)
    }

    @Test
    fun `an answer between two lost checks starts the count again`() {
        val r = runningJob()
        repeat(TrainingPollClock.LOST_CHECKS) {
            r.server.status = TrainingResult.Network
            r.tick()
            r.server.status = TrainingResult.Ok(JobStatus.Running)
            r.tick()
        }
        assertEquals("app: lost checks that are not in a row ended the watching", TrainingControl.STEP_RUNNING, r.train().step)
    }

    @Test
    fun `a check answered after the screens are closed queues none and a resume asks nothing`() {
        val r = runningJob()
        r.delayed.fire()
        assertFalse("app: back during a check did not leave the closing to the screens", r.flow.back())
        r.flow.closed()
        r.settle()
        assertEquals("app: closed screens queued the next check", 0, r.delayed.live)
        val before: Int = asks(r)
        r.flow.paused()
        r.flow.resumed()
        r.settle()
        assertEquals("app: a resume with the screens closed asked the job", before, asks(r))
        r.flow.open()
        r.settle()
        assertEquals("app: opening the screens did not ask the job once", before + 1, asks(r))
        assertEquals("app: the open screens queue no next check", 1, r.delayed.live)
    }

    @Test
    fun `an open that waits while a resume asks the job adds no second check`() {
        val r = runningJob()
        r.flow.open()
        r.flow.paused()
        r.flow.resumed()
        r.take.runAll()
        r.main.drain()
        assertEquals("app: two checks of one job run side by side", 1, r.io.pending)
        r.settle()
        assertEquals("app: the job does not show its step", TrainingControl.STEP_RUNNING, r.train().step)
    }
}
