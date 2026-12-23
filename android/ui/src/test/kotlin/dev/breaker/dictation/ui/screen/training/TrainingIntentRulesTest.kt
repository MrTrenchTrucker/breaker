package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The intent rules say an action is accepted when the page offers its control. The right-hand side
 * of each check is read from the rendered tree, so a rule and a screen that drift apart fail here.
 */
class TrainingIntentRulesTest {

    private val recordActions = listOf(
        TrainingActions.TRY_AGAIN, TrainingActions.KEEP, TrainingActions.DELETE_LAST, TrainingActions.NEXT,
        TrainingActions.CANCEL,
    )

    private val trainActions = listOf(
        TrainingActions.START, TrainingActions.STANDARD, TrainingActions.STANDARD_YES,
        TrainingActions.EVERYTHING, TrainingActions.EVERYTHING_YES, TrainingActions.AGAIN, TrainingActions.AGAIN_YES,
        TrainingActions.CANCEL,
    )

    private val unknownActions = listOf("training-bogus", "", TrainingActions.OPEN, "training-start ")

    /** True when [screen] holds an enabled Action whose intent is the setup intent of [action]. */
    private fun offers(screen: Screen, action: String): Boolean =
        screen.nodes.flatMap { it.flatten() }.any { it is Action && it.enabled && it.intent == ScreenIntent.Setup(action) }

    @Test
    fun theRecordRuleAgreesWithTheRenderedPageInEveryState() {
        var states = 0
        var accepted = 0
        for (phrase in listOf(1, 2)) for (stored in listOf(0, 3)) for (recording in listOf(false, true))
            for (kept in listOf(false, true)) for (note in listOf(RecordNote.NONE, RecordNote.TOO_SHORT, RecordNote.MIC_FAILED, RecordNote.DELETED))
                for (anyStored in listOf(false, true)) for (canNext in listOf(false, true)) {
                    val s = RecordState(
                        phrase = phrase, stored = stored, minimum = 10, usual = 15, most = 20, recording = recording,
                        kept = kept, note = note, anyStored = anyStored, canNext = canNext,
                    )
                    val screen = TrainingRecordScreen().render(s)
                    for (action in recordActions + unknownActions) {
                        val rule = TrainingIntentRules.acceptsRecord(action, s)
                        assertEquals("record rule for '$action' in $s", offers(screen, action), rule)
                        if (rule) accepted++
                    }
                    states++
                }
        assertEquals(256, states)
        assertTrue("no record action was ever accepted", accepted > 0)
    }

    @Test
    fun theTrainRuleAgreesWithTheRenderedPageInEveryState() {
        var states = 0
        var accepted = 0
        for (wake in listOf(0, 10)) for (send in listOf(0, 10)) for (step in TrainStep.entries)
            for (usingTrained in listOf(false, true)) for (anythingToDelete in listOf(false, true))
                for (confirm in Confirm.entries) {
                    val s = TrainState(
                        wakeStored = wake, sendStored = send, minimum = 10, step = step, failure = TrainFailure.NONE,
                        plainHttp = false, usingTrained = usingTrained, anythingToDelete = anythingToDelete, confirm = confirm,
                    )
                    val screen = TrainingTrainScreen().render(s)
                    for (action in trainActions + unknownActions) {
                        val rule = TrainingIntentRules.acceptsTrain(action, s)
                        assertEquals("train rule for '$action' in $s", offers(screen, action), rule)
                        if (rule) accepted++
                    }
                    states++
                }
        assertEquals(512, states)
        assertTrue("no training action was ever accepted", accepted > 0)
    }

    @Test
    fun cancelIsAcceptedOnlyWhileAConfirmationIsOpenOnTheTrainingPage() {
        val record = RecordState(1, 3, 10, 15, 20, false, false, RecordNote.NONE, true, false)
        assertFalse(TrainingIntentRules.acceptsRecord(TrainingActions.CANCEL, record))
        val idle = TrainState(10, 10, 10, TrainStep.IDLE, TrainFailure.NONE, false, true, true, Confirm.NONE)
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.CANCEL, idle))
        assertTrue(TrainingIntentRules.acceptsTrain(TrainingActions.CANCEL, idle.copy(confirm = Confirm.STANDARD)))
        assertTrue(TrainingIntentRules.acceptsTrain(TrainingActions.CANCEL, idle.copy(confirm = Confirm.EVERYTHING)))
    }

    @Test
    fun unknownActionNamesAreRefusedInEveryPage() {
        val record = RecordState(1, 3, 10, 15, 20, false, true, RecordNote.TOO_SHORT, true, true)
        val train = TrainState(10, 10, 10, TrainStep.IDLE, TrainFailure.NONE, false, true, true, Confirm.STANDARD)
        for (action in unknownActions) {
            assertFalse("record accepted '$action'", TrainingIntentRules.acceptsRecord(action, record))
            assertFalse("train accepted '$action'", TrainingIntentRules.acceptsTrain(action, train))
        }
    }

    @Test
    fun theOldDeleteAllNamesAreUnknownOnBothPages() {
        val record = RecordState(1, 3, 10, 15, 20, false, true, RecordNote.TOO_SHORT, true, true)
        val train = TrainState(10, 10, 10, TrainStep.IDLE, TrainFailure.NONE, false, true, true, Confirm.STANDARD)
        for (old in listOf("training-delete-all", "training-delete-all-yes")) {
            assertFalse("record accepted '$old'", TrainingIntentRules.acceptsRecord(old, record))
            assertFalse("train accepted '$old'", TrainingIntentRules.acceptsTrain(old, train))
        }
    }

    @Test
    fun startIsAcceptedOnlyWhenBothPhrasesHaveTheMinimumAndTheJobIsIdle() {
        val short = TrainState(9, 10, 10, TrainStep.IDLE, TrainFailure.NONE, false, false, false, Confirm.NONE)
        val enough = short.copy(wakeStored = 10)
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.START, short))
        assertTrue(TrainingIntentRules.acceptsTrain(TrainingActions.START, enough))
        assertFalse(TrainingIntentRules.acceptsTrain(TrainingActions.START, enough.copy(step = TrainStep.UPLOADING)))
    }
}
