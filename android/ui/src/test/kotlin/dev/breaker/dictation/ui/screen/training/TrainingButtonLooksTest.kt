package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.controls.ControlsFactors
import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The looks of the buttons in the questions of the training page: the confirm button is the
 * one filled button of its question, red only where it deletes everything, and the cancel button is
 * outlined under it. Both take the full width and the touch-target height.
 */
class TrainingButtonLooksTest {

    private val confirmLooks = listOf(
        Confirm.AGAIN to KitLook.RAISED,
        Confirm.STANDARD to KitLook.RAISED,
        Confirm.EVERYTHING to KitLook.DANGER,
    )

    /** The confirmation block of the training page while the question [confirm] is open. */
    private fun questionOf(confirm: Confirm): Box {
        val page = TrainingTrainScreen().render(catTrain(usingTrained = true, anythingToDelete = true, confirm = confirm))
        val block = page.nodes.flatMap { it.flatten() }.firstOrNull { it.id == TrainingIds.TRAIN_CONFIRM_BLOCK }
        return block as? Box ?: throw AssertionError("no question is drawn for $confirm")
    }

    private fun buttonsOf(confirm: Confirm): List<Action> = questionOf(confirm).children.filterIsInstance<Action>()

    @Test
    fun `each question has its confirm look over an outlined cancel`() {
        for ((confirm, look) in confirmLooks) {
            assertEquals(
                "the buttons of the question $confirm",
                listOf(TrainingIds.TRAIN_CONFIRM_YES to look, TrainingIds.TRAIN_CONFIRM_CANCEL to KitLook.OUTLINED),
                buttonsOf(confirm).map { it.id to it.kit },
            )
        }
    }

    @Test
    fun `each question has exactly one filled button`() {
        for ((confirm, _) in confirmLooks) {
            val filled = buttonsOf(confirm).filter { it.kit == KitLook.RAISED || it.kit == KitLook.DANGER }
            assertEquals("the filled buttons of the question $confirm", listOf(TrainingIds.TRAIN_CONFIRM_YES), filled.map { it.id })
        }
    }

    @Test
    fun `the two buttons of a question stand apart one under the other in the full width kit look`() {
        for ((confirm, _) in confirmLooks) {
            val block = questionOf(confirm)
            assertFalse("the question $confirm puts its buttons side by side", block.horizontal)
            assertTrue("the gap of the question $confirm is ${block.gap}", block.gap >= Space.S)
            for (button in buttonsOf(confirm)) {
                assertFalse("${button.id} of $confirm is a text row", button.kit == null || button.kit == KitLook.TEXT)
                assertFalse("${button.id} of $confirm is compact", button.compact)
            }
        }
        val drawing = mainSourceOf("render/ScreenRenderer.kt").substringAfter("private fun kitActionOf(").substringBefore("\n    }\n")
        assertTrue("a kit button does not take the full row", drawing.contains("view.layoutParams = rowParams()"))
        assertTrue("the touch target is ${ControlsFactors.TOUCH_MIN_DP}", ControlsFactors.TOUCH_MIN_DP >= 48f)
    }
}
