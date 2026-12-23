package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The drawn training page after a delete, for every end the app reports: the idle step with no failure or with one of the
 * three delete failures, with and without a trained model left on the phone. The page has no sentence that a training is
 * done and no check, and it has the start control.
 */
class TrainingAfterDeleteScreenTest {

    private val lines: List<Pair<Int, String?>> = listOf(
        TrainingControl.FAIL_NONE to null,
        TrainingControl.FAIL_DELETE_PENDING to TrainingTexts.DELETE_PENDING,
        TrainingControl.FAIL_THIS_PHONE to TrainingTexts.NOT_SAVED,
        TrainingControl.FAIL_NOT_TURNED_ON to TrainingTexts.NOT_TURNED_ON,
    )

    private fun page(failure: Int, modelLeft: Boolean): List<Node> {
        val facts = TrainingControl.TrainFacts(
            wakeStored = 0, sendStored = 0, minimum = 10, step = TrainingControl.STEP_IDLE, failure = failure,
            plainHttp = false, usingTrained = modelLeft, anythingToDelete = modelLeft, confirm = TrainingControl.CONFIRM_NONE,
        )
        return TrainingTrainScreen().render(facts.toState()).nodes.flatMap { it.flatten() }
    }

    @Test
    fun `the page after a delete has its failure line, no done sentence and no check`() {
        for ((failure, words) in lines) for (modelLeft in listOf(false, true)) {
            val nodes = page(failure, modelLeft)
            val texts = nodes.filterIsInstance<Label>().map { it.text }
            val shown = "failure $failure, model left $modelLeft"
            assertFalse("the done sentence is drawn: $shown", TrainingTexts.DONE in texts || TrainingTexts.INSTALLED in texts)
            assertFalse("the check is drawn: $shown", nodes.any { it.id == TrainingIds.TRAIN_MARK })
            assertEquals("failure lines: $shown", listOfNotNull(words), nodes.filter { it.id == TrainingIds.TRAIN_FAILURE }.map { (it as Label).text })
            assertTrue("no start control: $shown", nodes.any { it.id == TrainingIds.TRAIN_START })
        }
    }
}
