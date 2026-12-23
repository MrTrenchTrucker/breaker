package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The train-again rules: each action is accepted exactly when the training page draws its control,
 * and the confirmation code of train again maps to its own confirmation.
 */
class TrainingAgainRulesTest {

    private val againActions = listOf(TrainingActions.AGAIN, TrainingActions.AGAIN_YES, TrainingActions.CANCEL)

    /** True when [screen] holds an enabled Action whose intent is the setup intent of [action]. */
    private fun offers(screen: Screen, action: String): Boolean =
        screen.nodes.flatMap { it.flatten() }.any { it is Action && it.enabled && it.intent == ScreenIntent.Setup(action) }

    private fun trainState(
        step: TrainStep = TrainStep.IDLE,
        usingTrained: Boolean = false,
        confirm: Confirm = Confirm.NONE,
    ): TrainState = TrainState(
        wakeStored = 10, sendStored = 10, minimum = 10, step = step, failure = TrainFailure.NONE,
        plainHttp = false, usingTrained = usingTrained, anythingToDelete = true, confirm = confirm,
    )

    private fun trainFacts(confirm: Int): TrainingControl.TrainFacts = TrainingControl.TrainFacts(
        wakeStored = 10, sendStored = 10, minimum = 10, step = TrainingControl.STEP_IDLE,
        failure = TrainingControl.FAIL_NONE, plainHttp = false, usingTrained = true, anythingToDelete = true,
        confirm = confirm,
    )

    @Test
    fun `the again rules agree with the drawn page in every step, trained flag and confirmation`() {
        var states = 0
        var accepted = 0
        for (step in TrainStep.entries) for (usingTrained in listOf(false, true)) for (confirm in Confirm.entries) {
            val s = trainState(step = step, usingTrained = usingTrained, confirm = confirm)
            val screen = TrainingTrainScreen().render(s)
            for (action in againActions) {
                val rule = TrainingIntentRules.acceptsTrain(action, s)
                assertEquals("rule for '$action' in $s", offers(screen, action), rule)
                if (rule) accepted++
            }
            states++
        }
        assertEquals(TrainStep.entries.size * 2 * Confirm.entries.size, states)
        assertTrue("no again action is accepted in any state", accepted > 0)
    }

    @Test
    fun `train again and its confirmation are accepted only where the page draws them`() {
        val done = trainState(step = TrainStep.DONE)
        assertTrue(TrainingIntentRules.acceptsTrain(TrainingActions.AGAIN, done))
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.AGAIN_YES, done))
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.CANCEL, done))

        val open = done.copy(confirm = Confirm.AGAIN)
        assertTrue(TrainingIntentRules.acceptsTrain(TrainingActions.AGAIN_YES, open))
        assertTrue(TrainingIntentRules.acceptsTrain(TrainingActions.CANCEL, open))

        val running = trainState(step = TrainStep.RUNNING, usingTrained = true, confirm = Confirm.AGAIN)
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.AGAIN, running))
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.AGAIN_YES, running))
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.CANCEL, running))
    }

    @Test
    fun `the confirm code maps to again and an unknown code takes the none confirmation`() {
        assertEquals(Confirm.AGAIN, trainFacts(confirm = TrainingControl.CONFIRM_AGAIN).toState().confirm)
        for (code in listOf(4, -1)) {
            assertEquals(Confirm.NONE, trainFacts(confirm = code).toState().confirm)
        }
        assertTrue(trainFacts(confirm = TrainingControl.CONFIRM_AGAIN).toState().againConfirmOpen)
    }

    @Test
    fun `a train again name with a stray character is refused`() {
        val open = trainState(step = TrainStep.DONE, confirm = Confirm.AGAIN)
        for (name in listOf("training-again ", "training-again-y", "training-again-yes ")) {
            assertFalse("accepted '$name'", TrainingIntentRules.acceptsTrain(name, open))
        }
    }
}
