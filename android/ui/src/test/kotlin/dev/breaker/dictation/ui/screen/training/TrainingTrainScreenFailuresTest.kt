package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.theme.PaletteSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The training page's failure lines, the delete-everything control, and the two confirmation blocks.
 * Every state is built from [TrainState] directly.
 */
class TrainingTrainScreenFailuresTest {

    private fun state(
        wake: Int = 10,
        send: Int = 10,
        step: TrainStep = TrainStep.IDLE,
        failure: TrainFailure = TrainFailure.NONE,
        plainHttp: Boolean = false,
        usingTrained: Boolean = false,
        anythingToDelete: Boolean = false,
        confirm: Confirm = Confirm.NONE,
    ): TrainState = TrainState(
        wakeStored = wake, sendStored = send, minimum = 10, step = step, failure = failure,
        plainHttp = plainHttp, usingTrained = usingTrained, anythingToDelete = anythingToDelete, confirm = confirm,
    )

    private fun screen(s: TrainState): Screen = TrainingTrainScreen().render(s)

    private fun tree(s: TrainState): List<Node> = screen(s).nodes.flatMap { it.flatten() }

    private fun nodeOf(s: TrainState, id: String): Node? = tree(s).firstOrNull { it.id == id }

    private fun childIds(s: TrainState, id: String): List<String> =
        (nodeOf(s, id) as? Box ?: throw AssertionError("no box $id")).children.map { it.id }

    private fun labelOf(s: TrainState, id: String): Label =
        nodeOf(s, id) as? Label ?: throw AssertionError("no label $id in ${tree(s).map { it.id }}")

    private fun actionOf(s: TrainState, id: String): Action =
        nodeOf(s, id) as? Action ?: throw AssertionError("no action $id in ${tree(s).map { it.id }}")

    @Test
    fun eachFailureShowsItsWordsInDanger() {
        val failures = listOf(
            TrainFailure.NOT_SIGNED_IN to TrainingTexts.NOT_SIGNED_IN,
            TrainFailure.NO_SERVER to TrainingTexts.NO_SERVER,
            TrainFailure.TRY_LATER to TrainingTexts.TRY_LATER,
            TrainFailure.TRAINING_FAILED to TrainingTexts.TRAINING_FAILED,
            TrainFailure.NEEDS_MORE to TrainingTexts.NEEDS_MORE,
            TrainFailure.THIS_PHONE to TrainingTexts.NOT_SAVED,
            TrainFailure.NOT_TURNED_ON to TrainingTexts.NOT_TURNED_ON,
            TrainFailure.UPLOAD_REFUSED to TrainingTexts.UPLOAD_REFUSED,
        )
        assertEquals(8, failures.size)
        for ((failure, words) in failures) {
            val line = labelOf(state(failure = failure), "training.train.failure")
            assertEquals("text for $failure", words, line.text)
            assertEquals("colour for $failure", PaletteSlot.DANGER, line.color)
            assertEquals("role for $failure", TypeRole.BODY, line.role)
        }
    }

    @Test
    fun modelRefusedUsesItsOwnWordsOnPlainHttp() {
        val plain = labelOf(state(failure = TrainFailure.MODEL_REFUSED, plainHttp = true), "training.train.failure")
        assertEquals(TrainingTexts.PLAIN_HTTP_REFUSED, plain.text)
        assertEquals(PaletteSlot.DANGER, plain.color)
        val secure = labelOf(state(failure = TrainFailure.MODEL_REFUSED, plainHttp = false), "training.train.failure")
        assertEquals(TrainingTexts.MODEL_REFUSED, secure.text)
        assertEquals(PaletteSlot.DANGER, secure.color)
    }

    @Test
    fun deletePendingIsATextLineNotDanger() {
        val line = labelOf(state(failure = TrainFailure.DELETE_PENDING), "training.train.failure")
        assertEquals(TrainingTexts.DELETE_PENDING, line.text)
        assertEquals(PaletteSlot.TEXT, line.color)
        assertEquals(TypeRole.BODY, line.role)
    }

    @Test
    fun noFailureMeansNoFailureLine() {
        assertNull(nodeOf(state(failure = TrainFailure.NONE), "training.train.failure"))
    }

    @Test
    fun deleteEverythingIsOfferedOnlyWhenSomethingCanBeDeletedAndIdle() {
        val offered = actionOf(state(anythingToDelete = true), "training.train.everything")
        assertEquals(TrainingTexts.EVERYTHING_CONTROL, offered.text)
        assertEquals(KitLook.DANGER, offered.kit)
        assertEquals(Emphasis.DESTRUCTIVE, offered.emphasis)
        assertEquals(ScreenIntent.Setup(TrainingActions.EVERYTHING), offered.intent)
        assertNull(nodeOf(state(anythingToDelete = false), "training.train.everything"))
        assertNull(nodeOf(state(anythingToDelete = true, step = TrainStep.RUNNING), "training.train.everything"))
    }

    @Test
    fun standardConfirmationShowsItsBlockWithItsWordsAndIntents() {
        val s = state(usingTrained = true, confirm = Confirm.STANDARD)
        assertEquals(
            listOf(
                "training.train.confirm.question", "training.train.confirm.note",
                "training.train.confirm.yes", "training.train.confirm.cancel",
            ),
            childIds(s, "training.train.confirm.block"),
        )
        assertEquals(TrainingTexts.STANDARD_ASK, labelOf(s, "training.train.confirm.question").text)
        assertEquals(TrainingTexts.STANDARD_NOTE, labelOf(s, "training.train.confirm.note").text)
        val yes = actionOf(s, "training.train.confirm.yes")
        assertEquals(TrainingTexts.USE_STANDARD, yes.text)
        assertEquals(ScreenIntent.Setup(TrainingActions.STANDARD_YES), yes.intent)
        val cancel = actionOf(s, "training.train.confirm.cancel")
        assertEquals(TrainingTexts.CANCEL, cancel.text)
        assertEquals(ScreenIntent.Setup(TrainingActions.CANCEL), cancel.intent)
        assertEquals(PaletteSlot.SURFACE, (nodeOf(s, "training.train.confirm.block") as Box).background)
    }

    @Test
    fun everythingConfirmationShowsItsBlockWithItsWordsAndIntents() {
        val s = state(anythingToDelete = true, confirm = Confirm.EVERYTHING)
        assertEquals(TrainingTexts.EVERYTHING_ASK, labelOf(s, "training.train.confirm.question").text)
        assertEquals(TrainingTexts.EVERYTHING_NOTE, labelOf(s, "training.train.confirm.note").text)
        val yes = actionOf(s, "training.train.confirm.yes")
        assertEquals(TrainingTexts.DELETE, yes.text)
        assertEquals(ScreenIntent.Setup(TrainingActions.EVERYTHING_YES), yes.intent)
        assertEquals(ScreenIntent.Setup(TrainingActions.CANCEL), actionOf(s, "training.train.confirm.cancel").intent)
    }

    @Test
    fun aConfirmationOpensOnlyOnIdleAndWithItsControl() {
        assertNull(nodeOf(state(usingTrained = false, confirm = Confirm.STANDARD), "training.train.confirm.block"))
        assertNull(nodeOf(state(usingTrained = true, step = TrainStep.RUNNING, confirm = Confirm.STANDARD), "training.train.confirm.block"))
        assertNull(nodeOf(state(anythingToDelete = false, confirm = Confirm.EVERYTHING), "training.train.confirm.block"))
        assertNull(nodeOf(state(anythingToDelete = true, step = TrainStep.DONE, confirm = Confirm.EVERYTHING), "training.train.confirm.block"))
        assertNull(nodeOf(state(usingTrained = true), "training.train.confirm.block"))
    }
}
