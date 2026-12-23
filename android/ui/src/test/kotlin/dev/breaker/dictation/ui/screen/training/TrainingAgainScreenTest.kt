package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The train-again control and its confirmation on the training page. Every state is built from
 * [TrainState] and drawn by [TrainingTrainScreen]; each control is read from the rendered tree.
 */
class TrainingAgainScreenTest {

    private fun state(
        step: TrainStep = TrainStep.IDLE,
        failure: TrainFailure = TrainFailure.NONE,
        usingTrained: Boolean = false,
        anythingToDelete: Boolean = false,
        confirm: Confirm = Confirm.NONE,
    ): TrainState = TrainState(
        wakeStored = 10, sendStored = 10, minimum = 10, step = step, failure = failure,
        plainHttp = false, usingTrained = usingTrained, anythingToDelete = anythingToDelete, confirm = confirm,
    )

    private fun tree(s: TrainState): List<Node> = TrainingTrainScreen().render(s).nodes.flatMap { it.flatten() }

    private fun nodeOf(s: TrainState, id: String): Node? = tree(s).firstOrNull { it.id == id }

    private fun labelOf(s: TrainState, id: String): Label =
        nodeOf(s, id) as? Label ?: throw AssertionError("no label $id")

    private fun actionOf(s: TrainState, id: String): Action =
        nodeOf(s, id) as? Action ?: throw AssertionError("no action $id")

    @Test
    fun `the train again button is drawn in the done installed and idle with a trained model steps`() {
        val offeredIn = listOf(
            state(step = TrainStep.DONE),
            state(step = TrainStep.INSTALLED),
            state(step = TrainStep.IDLE, usingTrained = true),
        )
        for (s in offeredIn) {
            val button = actionOf(s, TrainingIds.TRAIN_AGAIN)
            assertEquals(TrainingTexts.AGAIN_CONTROL, button.text)
            assertEquals(ScreenIntent.Setup(TrainingActions.AGAIN), button.intent)
            assertEquals(KitLook.RAISED, button.kit)
            assertTrue("the button is disabled in $s", button.enabled)
        }
    }

    @Test
    fun `the train again button is absent in every other step and in idle without a trained model`() {
        for (step in listOf(
            TrainStep.CHECKING_EARLIER, TrainStep.UPLOADING, TrainStep.QUEUED, TrainStep.RUNNING, TrainStep.INSTALLING,
            TrainStep.DELETING, TrainStep.TO_STANDARD,
        )) {
            assertNull("drawn in $step", nodeOf(state(step = step, usingTrained = true), TrainingIds.TRAIN_AGAIN))
        }
        assertNull(nodeOf(state(step = TrainStep.IDLE, usingTrained = false), TrainingIds.TRAIN_AGAIN))
    }

    @Test
    fun `the train again button is the first control in the controls block`() {
        val idle = state(step = TrainStep.IDLE, usingTrained = true, anythingToDelete = true)
        val controls = nodeOf(idle, TrainingIds.TRAIN_CONTROLS) as? Box ?: throw AssertionError("no controls block")
        assertEquals(
            listOf(TrainingIds.TRAIN_AGAIN, TrainingIds.TRAIN_STANDARD, TrainingIds.TRAIN_EVERYTHING),
            controls.children.map { it.id },
        )
    }

    @Test
    fun `an open train again confirmation draws one block with its question note yes and cancel`() {
        val s = state(step = TrainStep.DONE, confirm = Confirm.AGAIN)
        assertEquals("confirm blocks drawn", 1, tree(s).count { it.id == TrainingIds.TRAIN_CONFIRM_BLOCK })
        assertEquals(TrainingTexts.AGAIN_ASK, labelOf(s, TrainingIds.TRAIN_CONFIRM_QUESTION).text)
        assertEquals(TrainingTexts.AGAIN_NOTE, labelOf(s, TrainingIds.TRAIN_CONFIRM_NOTE).text)
        val yes = actionOf(s, TrainingIds.TRAIN_CONFIRM_YES)
        assertEquals(TrainingTexts.AGAIN_CONTROL, yes.text)
        assertEquals(ScreenIntent.Setup(TrainingActions.AGAIN_YES), yes.intent)
        val cancel = actionOf(s, TrainingIds.TRAIN_CONFIRM_CANCEL)
        assertEquals(TrainingTexts.CANCEL, cancel.text)
        assertEquals(ScreenIntent.Setup(TrainingActions.CANCEL), cancel.intent)
    }

    @Test
    fun `the train again confirmation is drawn only while the control is offered`() {
        assertNull(nodeOf(state(step = TrainStep.RUNNING, usingTrained = true, confirm = Confirm.AGAIN), TrainingIds.TRAIN_CONFIRM_BLOCK))
        assertNull(nodeOf(state(step = TrainStep.IDLE, usingTrained = false, confirm = Confirm.AGAIN), TrainingIds.TRAIN_CONFIRM_BLOCK))
    }

    @Test
    fun `a failure line and the train again button are both drawn in the done step`() {
        val s = state(step = TrainStep.DONE, failure = TrainFailure.TRAINING_FAILED)
        assertEquals(TrainingTexts.TRAINING_FAILED, labelOf(s, TrainingIds.TRAIN_FAILURE).text)
        assertEquals(TrainingTexts.AGAIN_CONTROL, actionOf(s, TrainingIds.TRAIN_AGAIN).text)
    }
}
