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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The training page's start, progress and privacy lines, and the words and slot of each step line.
 * Every state is built from [TrainState] directly.
 */
class TrainingTrainScreenTest {

    private fun state(
        wake: Int = 0,
        send: Int = 0,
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
    fun idlePageHasTheApprovedTopOrder() {
        val expected = listOf(
            "training.train.titlebar", "training.train.rule", "training.train.gap.head",
            "training.train.text", "training.train.gap.body", "training.train.status",
            "training.train.privacy", "training.train.gap.controls", "training.train.controls",
            "training.train.stripe",
        )
        assertEquals(expected, screen(state()).nodes.map { it.id })
    }

    @Test
    fun notEnoughShowsTheCountsAndADisabledStart() {
        val s = state(wake = 3, send = 4)
        val line = labelOf(s, "training.train.notenough")
        assertEquals(TrainingTexts.notEnoughLine(10, 3, 4), line.text)
        assertEquals(TypeRole.BODY, line.role)
        assertEquals(PaletteSlot.TEXT_MUTED, line.color)
        val start = actionOf(s, "training.train.start")
        assertEquals(TrainingTexts.START, start.text)
        assertEquals(false, start.enabled)
        assertEquals(KitLook.RAISED, start.kit)
        assertEquals(Emphasis.PRIMARY, start.emphasis)
        assertEquals(ScreenIntent.Setup(TrainingActions.START), start.intent)
        assertEquals(
            listOf("training.train.notenough", "training.train.start", "training.train.startnote"),
            childIds(s, "training.train.status"),
        )
    }

    @Test
    fun enoughShowsAnEnabledStartAndNoNotEnoughLine() {
        val s = state(wake = 10, send = 12)
        assertNull(nodeOf(s, "training.train.notenough"))
        assertEquals(true, actionOf(s, "training.train.start").enabled)
        assertEquals(listOf("training.train.start", "training.train.startnote"), childIds(s, "training.train.status"))
        assertEquals(TrainingTexts.START_NOTE, labelOf(s, "training.train.startnote").text)
        assertEquals(PaletteSlot.TEXT_MUTED, labelOf(s, "training.train.startnote").color)
    }

    @Test
    fun plainHttpLineIsShownOnlyWhileIdle() {
        val idle = state(wake = 10, send = 10, plainHttp = true)
        val line = labelOf(idle, "training.train.plainhttp")
        assertEquals(TrainingTexts.PLAIN_HTTP_START, line.text)
        assertEquals(PaletteSlot.TEXT_MUTED, line.color)
        val uploading = state(wake = 10, send = 10, plainHttp = true, step = TrainStep.UPLOADING)
        assertNull(nodeOf(uploading, "training.train.plainhttp"))
    }

    @Test
    fun theUsingLineFollowsTheModelInUse() {
        assertEquals(TrainingTexts.USING_TRAINED, labelOf(state(usingTrained = true), "training.train.using").text)
        assertEquals(TrainingTexts.USING_STANDARD, labelOf(state(usingTrained = false), "training.train.using").text)
        val heading = labelOf(state(), "training.train.heading")
        assertEquals(TrainingTexts.TRAIN_HEADING, heading.text)
        assertEquals(TypeRole.DISPLAY, heading.role)
        assertEquals(PaletteSlot.TEXT_MUTED, heading.color)
    }

    @Test
    fun eachStepLineHasItsWordsAndSlot() {
        val steps = listOf(
            Triple(TrainStep.CHECKING_EARLIER, TrainingTexts.CHECKING_EARLIER, PaletteSlot.TEXT_MUTED),
            Triple(TrainStep.UPLOADING, TrainingTexts.UPLOADING, PaletteSlot.TEXT_MUTED),
            Triple(TrainStep.QUEUED, TrainingTexts.QUEUED, PaletteSlot.TEXT_MUTED),
            Triple(TrainStep.RUNNING, TrainingTexts.RUNNING, PaletteSlot.TEXT_MUTED),
            Triple(TrainStep.DONE, TrainingTexts.DONE, PaletteSlot.TEXT),
            Triple(TrainStep.INSTALLING, TrainingTexts.INSTALLING, PaletteSlot.TEXT_MUTED),
            Triple(TrainStep.INSTALLED, TrainingTexts.INSTALLED, PaletteSlot.TEXT),
            Triple(TrainStep.DELETING, TrainingTexts.DELETING, PaletteSlot.TEXT_MUTED),
            Triple(TrainStep.TO_STANDARD, TrainingTexts.TO_STANDARD, PaletteSlot.TEXT_MUTED),
        )
        assertEquals(9, steps.size)
        for ((step, words, color) in steps) {
            val s = state(wake = 10, send = 10, step = step)
            val line = labelOf(s, "training.train.step")
            assertEquals("text for $step", words, line.text)
            assertEquals("colour for $step", color, line.color)
            val installed = step == TrainStep.INSTALLED
            assertEquals("role for $step", if (installed) TypeRole.DISPLAY else TypeRole.BODY, line.role)
            assertEquals("bold face for $step", installed, line.italic)
            assertNull("no start control while $step", nodeOf(s, "training.train.start"))
        }
    }

    @Test
    fun theInstalledStepIsOneBoldLineAndTheCheckWithNoBar() {
        val s = state(step = TrainStep.INSTALLED, usingTrained = true)
        val line = labelOf(s, TrainingIds.TRAIN_STEP_LINE)
        assertEquals("Training is done. Your phrases are in use.", line.text)
        assertEquals("the finished line is not in the display role", TypeRole.DISPLAY, line.role)
        assertTrue("the finished line is not in the bold face", line.italic)
        assertEquals(listOf(TrainingIds.TRAIN_STEP_LINE, TrainingIds.TRAIN_MARK), childIds(s, TrainingIds.TRAIN_STATUS))
        assertNull("a bar is drawn beside the finished line", nodeOf(s, TrainingIds.TRAIN_PROGRESS))
    }

    @Test
    fun idleHasNoStepLine() {
        assertNull(nodeOf(state(wake = 10, send = 10), "training.train.step"))
    }

    @Test
    fun aJobThatIsNotIdleHidesStartStandardAndEverything() {
        val s = state(wake = 10, send = 10, step = TrainStep.UPLOADING, usingTrained = true, anythingToDelete = true)
        assertNull(nodeOf(s, "training.train.start"))
        assertNull(nodeOf(s, "training.train.standard"))
        assertNull(nodeOf(s, "training.train.everything"))
        assertNull(nodeOf(s, "training.train.startnote"))
    }

    @Test
    fun thePrivacyLineIsAlwaysShownInTheMutedSlot() {
        for (s in listOf(state(), state(step = TrainStep.RUNNING), state(step = TrainStep.INSTALLED, usingTrained = true))) {
            val line = labelOf(s, "training.train.privacy")
            assertEquals(TrainingTexts.PRIVACY, line.text)
            assertEquals(PaletteSlot.TEXT_MUTED, line.color)
            assertEquals(TypeRole.BODY, line.role)
        }
    }

    @Test
    fun theStandardControlIsOfferedWhenTrainedAndIdle() {
        val s = state(usingTrained = true)
        val standard = actionOf(s, "training.train.standard")
        assertEquals(TrainingTexts.STANDARD_CONTROL, standard.text)
        assertEquals(KitLook.OUTLINED, standard.kit)
        assertEquals(Emphasis.SECONDARY, standard.emphasis)
        assertEquals(ScreenIntent.Setup(TrainingActions.STANDARD), standard.intent)
        assertNull(nodeOf(state(usingTrained = false), "training.train.standard"))
    }

    @Test
    fun theProgressSlotFollowsTheStepLineWhileTheJobIsQueuedOrRunningAndNowhereElse() {
        for (step in listOf(TrainStep.QUEUED, TrainStep.RUNNING)) {
            val s = state(wake = 10, send = 10, step = step)
            assertEquals(
                "the progress slot is not drawn after the step line for $step",
                listOf(TrainingIds.TRAIN_STEP_LINE, TrainingIds.TRAIN_PROGRESS),
                childIds(s, TrainingIds.TRAIN_STATUS),
            )
        }
        for (step in listOf(TrainStep.IDLE, TrainStep.CHECKING_EARLIER, TrainStep.UPLOADING, TrainStep.DONE, TrainStep.INSTALLING, TrainStep.INSTALLED, TrainStep.DELETING, TrainStep.TO_STANDARD)) {
            assertNull("a progress slot is drawn for $step", nodeOf(state(wake = 10, send = 10, step = step), TrainingIds.TRAIN_PROGRESS))
        }
    }

    @Test
    fun theCheckSlotFollowsTheStepLineOnceTheJobIsDoneOrInstalledAndNotBefore() {
        for (step in listOf(TrainStep.DONE, TrainStep.INSTALLED)) {
            val s = state(wake = 10, send = 10, step = step)
            assertEquals(
                "the check slot is not drawn after the step line for $step",
                listOf(TrainingIds.TRAIN_STEP_LINE, TrainingIds.TRAIN_MARK),
                childIds(s, TrainingIds.TRAIN_STATUS),
            )
        }
        for (step in listOf(TrainStep.IDLE, TrainStep.CHECKING_EARLIER, TrainStep.UPLOADING, TrainStep.QUEUED, TrainStep.RUNNING, TrainStep.INSTALLING, TrainStep.DELETING, TrainStep.TO_STANDARD)) {
            assertNull("a check slot is drawn for $step", nodeOf(state(wake = 10, send = 10, step = step), TrainingIds.TRAIN_MARK))
        }
    }

    @Test
    fun theDoneStepKeepsItsWordsAndItsSlotIsOnlyAPlaceForTheCheck() {
        val s = state(wake = 10, send = 10, step = TrainStep.DONE)
        assertEquals(TrainingTexts.DONE, labelOf(s, TrainingIds.TRAIN_STEP_LINE).text)
        val slot = nodeOf(s, TrainingIds.TRAIN_MARK) as? Box ?: throw AssertionError("the check slot is not a box")
        assertTrue("the check slot holds children: ${slot.children.map { it.id }}", slot.children.isEmpty())
    }
}
