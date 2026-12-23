package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutCommentsAndStrings
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The questions of the training page: an open question stands in the place of the control that opened it, cancel
 * brings that control back, and a question that opens is scrolled into view once. No JVM test builds the host view,
 * so its part is read from the source.
 */
class TrainingQuestionTest {

    private val controls = listOf(
        Confirm.AGAIN to TrainingIds.TRAIN_AGAIN,
        Confirm.STANDARD to TrainingIds.TRAIN_STANDARD,
        Confirm.EVERYTHING to TrainingIds.TRAIN_EVERYTHING,
    )

    private fun page(confirm: Confirm): TrainState = catTrain(usingTrained = true, anythingToDelete = true, confirm = confirm)

    private fun actionsOf(state: TrainState): List<Action> =
        TrainingTrainScreen().render(state).nodes.flatMap { it.flatten() }.filterIsInstance<Action>()

    private fun openersIn(state: TrainState): List<String> {
        val openers = controls.map { it.second }
        return actionsOf(state).map { it.id }.filter { it in openers }
    }

    @Test
    fun `the control that opened a question is not drawn while the question is open, and cancel brings it back`() {
        val all = controls.map { it.second }
        for ((confirm, opener) in controls) {
            assertEquals("the controls beside the question $confirm", all - opener, openersIn(page(confirm)))
        }
        assertEquals("the controls with no question open", all, openersIn(page(Confirm.NONE)))
    }

    @Test
    fun `a page never holds two train again buttons`() {
        val steps = listOf(TrainStep.IDLE, TrainStep.DONE, TrainStep.INSTALLED)
        for (step in steps) for (confirm in Confirm.entries) {
            val state = page(confirm).copy(step = step)
            val same = actionsOf(state).filter { it.text == TrainingTexts.AGAIN_CONTROL }
            assertEquals("train again buttons in $state", listOf(KitLook.RAISED), same.map { it.kit })
        }
    }

    @Test
    fun `a tap on the control of the open question is refused`() {
        val opener = mapOf(
            Confirm.AGAIN to TrainingActions.AGAIN,
            Confirm.STANDARD to TrainingActions.STANDARD,
            Confirm.EVERYTHING to TrainingActions.EVERYTHING,
        )
        for ((confirm, action) in opener) {
            assertTrue("$action is refused with no question open", TrainingIntentRules.acceptsTrain(action, page(Confirm.NONE)))
            assertFalse("$action is accepted while its question is open", TrainingIntentRules.acceptsTrain(action, page(confirm)))
            val drawn = actionsOf(page(confirm)).any { it.intent == ScreenIntent.Setup(action) }
            assertFalse("$action is drawn while its question is open", drawn)
        }
    }

    @Test
    fun `a question is brought into view when it opens and not on a redraw`() {
        val none = page(Confirm.NONE)
        val again = page(Confirm.AGAIN)
        assertTrue("the first page with a question", opensQuestion(null, again))
        assertTrue("a question over a page without one", opensQuestion(none, again))
        assertTrue("another question in the place of the open one", opensQuestion(page(Confirm.STANDARD), again))
        assertFalse("the same question drawn again", opensQuestion(again, again.copy(wakeStored = 11)))
        assertFalse("a page with no question", opensQuestion(again, none))
        assertFalse("a question the step does not show", opensQuestion(none, again.copy(step = TrainStep.RUNNING)))
    }

    /** The named problems with the way the host and the scroll in [text] bring an open question into view. */
    private fun revealProblemsIn(text: String): List<String> {
        val flat = withoutCommentsAndStrings(text).replace(Regex("""\s+"""), "")
        return listOfNotNull(
            "the question is not asked for after the page is drawn".takeUnless {
                flat.contains("draw()if(opensQuestion(before,shown))revealOnceLaidOut(this,TrainingIds.TRAIN_CONFIRM_BLOCK)")
            },
            "the scroll does not wait for the layout".takeUnless {
                flat.contains("overridefunonGlobalLayout(){root.viewTreeObserver.removeOnGlobalLayoutListener(this)")
            },
            "the whole question is not scrolled into view".takeUnless {
                flat.contains("findTagged(root,id)?:returnview.requestRectangleOnScreen(Rect(0,0,view.width,view.height),true)")
            },
        )
    }

    @Test
    fun `the host scrolls a question that opens into view once the page is laid out`() {
        val host = mainSourceOf("screen/training/TrainingHostView.kt") + mainSourceOf("render/SlotViews.kt")
        assertEquals("problems in the real host", emptyList<String>(), revealProblemsIn(host))
        val edits = listOf(
            "if (opensQuestion(before, shown)) revealOnceLaidOut(this, TrainingIds.TRAIN_CONFIRM_BLOCK)" to "",
            "root.viewTreeObserver.removeOnGlobalLayoutListener(this)" to "",
            "view.requestRectangleOnScreen(" to "view.invalidate(",
        )
        for ((old, new) in edits) {
            assertEquals("the text to change is not in the host once: $old", 2, host.split(old).size)
            assertEquals("problems with '$old' changed", 1, revealProblemsIn(host.replace(old, new)).size)
        }
    }
}
