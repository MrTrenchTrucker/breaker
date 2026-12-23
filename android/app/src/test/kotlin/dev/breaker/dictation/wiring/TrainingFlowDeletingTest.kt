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
 * The deleting step of the training page: it is drawn before any worker runs, a second tap starts nothing, every
 * failing part ends the step with its failure, and the page shows the step again when the screens are left and opened
 * while the delete runs, also when the screens are built again. Real files in a temporary folder; no thread.
 */
class TrainingFlowDeletingTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** The three confirmed calls: the control that asks, and its yes. */
    private val confirmed: List<Pair<String, String>> = listOf(
        TrainingControl.ACTION_AGAIN to TrainingControl.ACTION_AGAIN_YES,
        TrainingControl.ACTION_EVERYTHING to TrainingControl.ACTION_EVERYTHING_YES,
        TrainingControl.ACTION_STANDARD to TrainingControl.ACTION_STANDARD_YES,
    )

    /** The step the page shows while the call of [yes] runs. */
    private fun stepOf(yes: String): Int =
        if (yes == TrainingControl.ACTION_STANDARD_YES) TrainingControl.STEP_TO_STANDARD else TrainingControl.STEP_DELETING

    /** A rig in its own folder on the idle training page, with two wake recordings and a trained model. */
    private fun idlePage(): TrainingFlowRig {
        val r = TrainingFlowRig(tmp.newFolder())
        r.seed(PhraseKind.WAKE, 2)
        r.trained = true
        r.toTrainingPage()
        return r
    }

    /** [idlePage] with train again confirmed and its server calls waiting on the server worker. */
    private fun deleteAtTheServer(): TrainingFlowRig {
        val r = idlePage()
        r.flow.onAction(TrainingControl.ACTION_AGAIN)
        r.settle()
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.take.runAll()
        r.main.drain()
        assertEquals("app: the server delete is not waiting on the server worker", 1, r.io.pending)
        return r
    }

    private fun deletes(r: TrainingFlowRig): Int = r.server.calls.count { it == "delete samples" }

    @Test
    fun `each confirmed call draws its own step with no question before any worker runs`() {
        for ((ask, yes) in confirmed) {
            val r = idlePage()
            r.flow.onAction(ask)
            r.settle()
            r.flow.onAction(yes)
            r.main.drain()
            assertEquals("app: $yes did not draw its step at once", stepOf(yes), r.train().step)
            assertEquals("app: $yes left its question open", TrainingControl.CONFIRM_NONE, r.train().confirm)
            assertEquals("app: $yes shows a failure at the start", TrainingControl.FAIL_NONE, r.train().failure)
            assertEquals("app: $yes did not wait on the take worker", 1, r.take.pending)
            assertEquals("app: a model went out before the page came", 0, r.slot.removals)
            r.settle()
        }
    }

    @Test
    fun `a second tap of any confirmed call starts nothing while one runs`() {
        for ((_, yes) in confirmed) {
            val r = idlePage()
            r.flow.onAction(yes)
            for ((_, second) in confirmed) r.flow.onAction(second)
            assertEquals("app: a tap after $yes queued more work", 1, r.take.pending)
            r.server.duringDeleteSamples = { for ((_, late) in confirmed) r.flow.onAction(late) }
            r.settle()
            assertEquals("app: taps after $yes removed the model more than once", 1, r.slot.removals)
            assertTrue("app: taps after $yes sent more than one server delete", deletes(r) <= 1)
        }
    }

    @Test
    fun `back to the standard phrases ends the deleting step and keeps the recordings`() {
        val r = idlePage()
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.settle()
        assertEquals("app: the standard phrases did not end on idle", TrainingControl.STEP_IDLE, r.train().step)
        assertEquals("app: the standard phrases asked the server", emptyList<String>(), r.server.calls)
        assertEquals("app: the standard phrases deleted a recording", 2, r.train().wakeStored)
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.settle()
        assertEquals("app: a later tap did nothing after the call ended", 2, r.slot.removals)
    }

    @Test
    fun `a failure of each part ends the deleting step and is shown`() {
        val parts: List<Triple<String, (TrainingFlowRig) -> Unit, Int>> = listOf(
            Triple("server recordings", { r -> r.server.deleteSamples = TrainingResult.Network }, TrainingControl.FAIL_DELETE_PENDING),
            Triple("server model", { r -> r.server.deleteModel = TrainingResult.Refused }, TrainingControl.FAIL_DELETE_PENDING),
            Triple("model on the phone", { r -> r.slot.removed = false }, TrainingControl.FAIL_THIS_PHONE),
        )
        for (yes in listOf(TrainingControl.ACTION_AGAIN_YES, TrainingControl.ACTION_EVERYTHING_YES)) {
            for ((part, breakIt, failure) in parts) {
                val r = idlePage()
                breakIt(r)
                r.flow.onAction(yes)
                r.settle()
                assertEquals("app: $yes with a failed $part does not show its failure", failure, r.train().failure)
                assertEquals("app: $yes with a failed $part did not end on idle", TrainingControl.STEP_IDLE, r.train().step)
            }
        }
    }

    @Test
    fun `train again from a finished job ends on idle when its delete fails`() {
        val r = TrainingFlowRig(tmp.newFolder())
        r.saveJob("job-1")
        r.server.status = TrainingResult.Ok(JobStatus.Done)
        r.server.download = TrainingResult.Ok(fakeModelReply())
        r.flow.open()
        r.settle()
        r.server.deleteSamples = TrainingResult.Network
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.settle()
        assertEquals("app: the failed delete did not end on idle", TrainingControl.STEP_IDLE, r.train().step)
    }

    @Test
    fun `a question asked while the delete runs is not open after it`() {
        val r = idlePage()
        r.server.deleteSamples = TrainingResult.Network
        r.flow.onAction(TrainingControl.ACTION_AGAIN_YES)
        r.flow.onAction(TrainingControl.ACTION_EVERYTHING)
        r.settle()
        assertEquals("app: a question opened by itself after the delete", TrainingControl.CONFIRM_NONE, r.train().confirm)
    }

    @Test
    fun `leaving while the delete runs closes the screens and coming back shows the deleting step`() {
        val r = deleteAtTheServer()
        val records: Int = r.control.records.size
        val trains: Int = r.control.trains.size
        assertFalse("app: back while the delete runs opened the recording page", r.flow.back())
        r.flow.closed()
        r.flow.open()
        r.take.runAll()
        r.main.drain()
        assertTrue("app: coming back drew no training page", r.control.trains.size > trains)
        assertEquals("app: coming back does not show the deleting step", TrainingControl.STEP_DELETING, r.train().step)
        assertEquals("app: the recording page came up while the delete runs", records, r.control.records.size)
        r.settle()
        assertEquals("app: the finished delete did not open the recording page at zero", 0, r.record().stored)
        assertEquals("app: coming back sent another delete", 1, deletes(r))
    }

    @Test
    fun `screens built again while the delete runs show the deleting step and take taps after it ends`() {
        val r = deleteAtTheServer()
        val records: Int = r.control.records.size
        val again: TrainingFlow = r.restarted()
        again.open()
        r.take.runAll()
        r.main.drain()
        assertEquals("app: the new screens do not show the deleting step", TrainingControl.STEP_DELETING, r.train().step)
        assertEquals("app: the new screens drew the recording page while the delete runs", records, r.control.records.size)
        again.onAction(TrainingControl.ACTION_EVERYTHING_YES)
        assertEquals("app: the new screens started a second delete", 0, r.take.pending)
        r.trained = false
        r.settle()
        assertEquals("app: the delete ran more than once", 1, deletes(r))
        assertEquals("app: the new screens do not end on phrase one", 1, r.record().phrase)
        again.micTap()
        r.settle()
        assertEquals("app: the new screens take no tap after the delete ended", 1, r.capture.starts)
    }

    @Test
    fun `screens built again while the standard phrases come back show that step and not the deleting one`() {
        val r = idlePage()
        r.flow.onAction(TrainingControl.ACTION_STANDARD_YES)
        r.main.drain()
        r.restarted().open()
        r.main.drain()
        assertEquals("app: the new screens do not show the step that runs", TrainingControl.STEP_TO_STANDARD, r.train().step)
        r.settle()
    }

    @Test
    fun `screens built again show the failure of the delete they joined`() {
        val r = deleteAtTheServer()
        r.server.deleteSamples = TrainingResult.Network
        val again: TrainingFlow = r.restarted()
        again.open()
        r.main.drain()
        val trains: Int = r.control.trains.size
        r.settle()
        val after: List<TrainingControl.TrainFacts> = r.control.trains.drop(trains)
        assertEquals("app: the two screens did not each show the failure", 2, after.count { it.failure == TrainingControl.FAIL_DELETE_PENDING })
        assertTrue("app: a screen shows the deleting step at the end", after.last().step != TrainingControl.STEP_DELETING)
    }

    @Test
    fun `a sign-out during the delete ends the deleting step and tells that the server delete is owed`() {
        val r = deleteAtTheServer()
        r.server.duringDeleteSamples = { r.signedIn = false }
        r.settle()
        assertFalse("app: the deleting step stayed after the sign-out", r.train().step == TrainingControl.STEP_DELETING)
        assertEquals("app: the owed server delete is not told", TrainingControl.FAIL_DELETE_PENDING, r.train().failure)
        assertFalse("app: a delete went out after the sign-out", r.server.calls.contains("delete model"))
    }
}
