package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The train-again words, read letter for letter, and the shared names the control is built from:
 * the action names, the confirmation code and the node id.
 */
class TrainingAgainWordsTest {

    @Test
    fun `the train again control word is the approved text`() {
        assertEquals("Train again", TrainingTexts.AGAIN_CONTROL)
    }

    @Test
    fun `the train again question is the approved text`() {
        assertEquals("Train again?", TrainingTexts.AGAIN_ASK)
    }

    @Test
    fun `the train again note is the approved text`() {
        assertEquals(
            "This deletes your trained phrases and recordings, then you record them again. " +
                "The standard phrases are used until your new training is done.",
            TrainingTexts.AGAIN_NOTE,
        )
    }

    @Test
    fun `the train again action names and the confirmation code are the shared interface`() {
        assertEquals("training-again", TrainingControl.ACTION_AGAIN)
        assertEquals("training-again-yes", TrainingControl.ACTION_AGAIN_YES)
        assertEquals(3, TrainingControl.CONFIRM_AGAIN)
        assertEquals(TrainingControl.ACTION_AGAIN, TrainingActions.AGAIN)
        assertEquals(TrainingControl.ACTION_AGAIN_YES, TrainingActions.AGAIN_YES)
    }

    @Test
    fun `the train again node id is training train again`() {
        assertEquals("training.train.again", TrainingIds.TRAIN_AGAIN)
    }
}
