package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The training page while a delete runs, or while the standard phrases come back: the line of that step stands in the
 * place of the step line, and no control that would start a call is drawn or accepted, whichever question is open and
 * whatever is stored. Going back to the standard phrases deletes no recording, so it has words of its own.
 */
class TrainingDeletingScreenTest {

    private val lines = listOf(
        TrainStep.DELETING to "Deleting your training...",
        TrainStep.TO_STANDARD to "Going back to the standard phrases...",
    )

    private fun states(): List<TrainState> = lines.flatMap { (step, _) -> statesOf(step) }

    /** The step [step] with every confirmation, with and without a trained model and something to delete. */
    private fun statesOf(step: TrainStep): List<TrainState> = Confirm.entries.flatMap { confirm ->
        listOf(false, true).map { any ->
            TrainState(
                wakeStored = 10, sendStored = 10, minimum = 10, step = step, failure = TrainFailure.NONE,
                plainHttp = true, usingTrained = any, anythingToDelete = any, confirm = confirm,
            )
        }
    }

    private fun tree(s: TrainState): List<Node> = TrainingTrainScreen().render(s).nodes.flatMap { it.flatten() }

    @Test
    fun `the line of the running step stands in the place of the step line`() {
        for ((step, words) in lines) for (s in statesOf(step)) {
            val drawn = tree(s).filter { it.id == TrainingIds.TRAIN_STEP_LINE }
            assertEquals("step lines in $s", listOf(words), drawn.map { (it as Label).text })
        }
    }

    @Test
    fun `no control and no question is drawn while the delete runs`() {
        for (s in states()) {
            val setups = tree(s).filterIsInstance<Action>().filter { it.intent is ScreenIntent.Setup }
            assertTrue("controls drawn in $s are ${setups.map { it.id }}", setups.isEmpty())
            assertFalse("a question is drawn in $s", tree(s).any { it.id == TrainingIds.TRAIN_CONFIRM_BLOCK })
        }
    }

    @Test
    fun `no training action is accepted while the delete runs`() {
        val actions = listOf(
            TrainingActions.START, TrainingActions.AGAIN, TrainingActions.AGAIN_YES, TrainingActions.STANDARD,
            TrainingActions.STANDARD_YES, TrainingActions.EVERYTHING, TrainingActions.EVERYTHING_YES, TrainingActions.CANCEL,
        )
        for (s in states()) for (action in actions) {
            assertFalse("$action is accepted in $s", TrainingIntentRules.acceptsTrain(action, s))
        }
    }
}
