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
 * Every end of the two deletes of the training page, train again and delete everything, each started from a finished
 * training: no page drawn after the confirmation says that a training is done. Real files in a temporary folder; no thread.
 */
class TrainingFlowDeleteEndsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** One end of a delete: its name, what makes it happen, and the failure line it shows. */
    private class End(val name: String, val failure: Int, val arrange: (TrainingFlowRig) -> Unit)

    private val ends: List<End> = listOf(
        End("a clean delete", TrainingControl.FAIL_NONE) { },
        End("no line to the server", TrainingControl.FAIL_DELETE_PENDING) { r ->
            r.server.deleteSamples = TrainingResult.Network
            r.server.deleteModel = TrainingResult.Network
        },
        End("a refused server model delete", TrainingControl.FAIL_DELETE_PENDING) { r -> r.server.deleteModel = TrainingResult.Refused },
        End("a model that stays on the phone", TrainingControl.FAIL_THIS_PHONE) { r -> r.slot.removed = false },
    )

    /** A rig in its own folder with two wake recordings and a finished job, opened: the page shows the installed step. */
    private fun installed(): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.newFolder())
        r.seed(PhraseKind.WAKE, 2)
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.flow.open()
        r.settle()
        assertEquals("app: the page does not start from a finished training", TrainingControl.STEP_INSTALLED, r.train().step)
        return r
    }

    @Test
    fun `no page after a delete says that a training is done, however the delete ends`() {
        val finished: List<Int> = listOf(TrainingControl.STEP_DONE, TrainingControl.STEP_INSTALLED)
        for (yes in listOf(TrainingControl.ACTION_AGAIN_YES, TrainingControl.ACTION_EVERYTHING_YES)) {
            for (end in ends) {
                val r = installed()
                end.arrange(r)
                val before: Int = r.control.trains.size
                r.flow.onAction(yes)
                r.settle()
                val drawn: List<TrainingControl.TrainFacts> = r.control.trains.drop(before)
                assertTrue("app: $yes with ${end.name} drew no training page", drawn.isNotEmpty())
                assertEquals("app: $yes with ${end.name} says that a training is done", emptyList<Int>(), drawn.map { it.step }.filter { it in finished })
                if (end.failure != TrainingControl.FAIL_NONE) {
                    assertEquals("app: $yes with ${end.name} does not show its failure", end.failure, r.train().failure)
                    assertEquals("app: $yes with ${end.name} did not end on idle", TrainingControl.STEP_IDLE, r.train().step)
                }
            }
        }
    }
}
