package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.BottomStripes
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.confirmBlock
import dev.breaker.dictation.ui.screen.settings.sectionLabel
import dev.breaker.dictation.ui.screen.titleBar

/*
 * The training page: which model is in use, the start control and the state of the job, the
 * privacy line, and the controls that train again, go back to the standard phrases or delete
 * everything, with the confirmation block of whichever one is open.
 */
internal class TrainingTrainScreen {

    /** The tree for the training page in [state]. */
    fun render(state: TrainState): Screen = Screen(
        id = TrainingIds.TRAIN_SCREEN,
        title = TrainingTexts.TITLE,
        nodes = buildList<Node> {
            addAll(titleBar(TrainingIds.TRAIN_SCREEN, TrainingTexts.TITLE))
            add(Spacer(TrainingIds.TRAIN_GAP_HEAD, Space.L))
            add(block(TrainingIds.TRAIN_TEXT, buildList<Node> {
                add(sectionLabel(TrainingIds.TRAIN_HEADING, TrainingTexts.TRAIN_HEADING))
                add(mutedLine(TrainingIds.TRAIN_USING, TrainingTexts.usingLine(state.usingTrained)))
            }))
            add(Spacer(TrainingIds.TRAIN_GAP_BODY, Space.L))
            add(block(TrainingIds.TRAIN_STATUS, statusNodes(state)))
            add(mutedLine(TrainingIds.TRAIN_PRIVACY, TrainingTexts.PRIVACY))
            add(Spacer(TrainingIds.TRAIN_GAP_CONTROLS, Space.L))
            add(block(TrainingIds.TRAIN_CONTROLS, controlNodes(state)))
            add(BottomStripes(TrainingIds.TRAIN_STRIPE, plain = true))
        },
    )

    /**
     * The start control and its lines while the job is idle, then the line of the step, then the slot of the
     * progress bar or of the check, then the failure line.
     */
    private fun statusNodes(state: TrainState): List<Node> = buildList<Node> {
        if (state.startOffered) {
            if (!state.bothEnough) {
                add(mutedLine(TrainingIds.TRAIN_NOT_ENOUGH, TrainingTexts.notEnoughLine(state.minimum, state.wakeStored, state.sendStored)))
            }
            add(Action(
                TrainingIds.TRAIN_START, TrainingTexts.START, enabled = state.bothEnough, emphasis = Emphasis.PRIMARY,
                intent = ScreenIntent.Setup(TrainingActions.START), kit = KitLook.RAISED,
            ))
            add(mutedLine(TrainingIds.TRAIN_START_NOTE, TrainingTexts.START_NOTE))
            if (state.plainHttp) add(mutedLine(TrainingIds.TRAIN_PLAIN_HTTP, TrainingTexts.PLAIN_HTTP_START))
        }
        stepLine(state.step)?.let { add(it) }
        if (state.progressOffered) add(Box(TrainingIds.TRAIN_PROGRESS))
        if (state.markOffered) add(Box(TrainingIds.TRAIN_MARK))
        failureLine(state)?.let { add(it) }
    }

    /** The controls that train again, go back to the standard phrases or delete everything, and the confirmation of the one open in the place of its control. */
    private fun controlNodes(state: TrainState): List<Node> = buildList<Node> {
        if (state.againOffered) add(Action(
            TrainingIds.TRAIN_AGAIN, TrainingTexts.AGAIN_CONTROL, intent = ScreenIntent.Setup(TrainingActions.AGAIN),
            kit = KitLook.RAISED,
        ))
        if (state.standardOffered) add(Action(
            TrainingIds.TRAIN_STANDARD, TrainingTexts.STANDARD_CONTROL, intent = ScreenIntent.Setup(TrainingActions.STANDARD),
            kit = KitLook.OUTLINED,
        ))
        if (state.deleteEverythingOffered) add(Action(
            TrainingIds.TRAIN_EVERYTHING, TrainingTexts.EVERYTHING_CONTROL, emphasis = Emphasis.DESTRUCTIVE,
            intent = ScreenIntent.Setup(TrainingActions.EVERYTHING), kit = KitLook.DANGER,
        ))
        if (state.standardConfirmOpen) add(confirmBlock(
            blockId = TrainingIds.TRAIN_CONFIRM_BLOCK,
            questionId = TrainingIds.TRAIN_CONFIRM_QUESTION,
            question = TrainingTexts.STANDARD_ASK,
            noteId = TrainingIds.TRAIN_CONFIRM_NOTE,
            note = TrainingTexts.STANDARD_NOTE,
            confirmId = TrainingIds.TRAIN_CONFIRM_YES,
            confirmText = TrainingTexts.USE_STANDARD,
            confirmIntent = ScreenIntent.Setup(TrainingActions.STANDARD_YES),
            cancelId = TrainingIds.TRAIN_CONFIRM_CANCEL,
            cancelText = TrainingTexts.CANCEL,
            cancelIntent = ScreenIntent.Setup(TrainingActions.CANCEL),
        ))
        if (state.everythingConfirmOpen) add(confirmBlock(
            blockId = TrainingIds.TRAIN_CONFIRM_BLOCK,
            questionId = TrainingIds.TRAIN_CONFIRM_QUESTION,
            question = TrainingTexts.EVERYTHING_ASK,
            noteId = TrainingIds.TRAIN_CONFIRM_NOTE,
            note = TrainingTexts.EVERYTHING_NOTE,
            confirmId = TrainingIds.TRAIN_CONFIRM_YES,
            confirmText = TrainingTexts.DELETE,
            confirmIntent = ScreenIntent.Setup(TrainingActions.EVERYTHING_YES),
            cancelId = TrainingIds.TRAIN_CONFIRM_CANCEL,
            cancelText = TrainingTexts.CANCEL,
            cancelIntent = ScreenIntent.Setup(TrainingActions.CANCEL),
            confirmLook = KitLook.DANGER,
        ))
        if (state.againConfirmOpen) add(confirmBlock(
            blockId = TrainingIds.TRAIN_CONFIRM_BLOCK,
            questionId = TrainingIds.TRAIN_CONFIRM_QUESTION,
            question = TrainingTexts.AGAIN_ASK,
            noteId = TrainingIds.TRAIN_CONFIRM_NOTE,
            note = TrainingTexts.AGAIN_NOTE,
            confirmId = TrainingIds.TRAIN_CONFIRM_YES,
            confirmText = TrainingTexts.AGAIN_CONTROL,
            confirmIntent = ScreenIntent.Setup(TrainingActions.AGAIN_YES),
            cancelId = TrainingIds.TRAIN_CONFIRM_CANCEL,
            cancelText = TrainingTexts.CANCEL,
            cancelIntent = ScreenIntent.Setup(TrainingActions.CANCEL),
        ))
    }

    /** The line that says where the job is, or null while it is idle. */
    private fun stepLine(step: TrainStep): Label? = when (step) {
        TrainStep.IDLE -> null
        TrainStep.CHECKING_EARLIER -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.CHECKING_EARLIER)
        TrainStep.UPLOADING -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.UPLOADING)
        TrainStep.QUEUED -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.QUEUED)
        TrainStep.RUNNING -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.RUNNING)
        TrainStep.DONE -> noticeLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.DONE, danger = false)
        TrainStep.INSTALLING -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.INSTALLING)
        TrainStep.DELETING -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.DELETING)
        TrainStep.TO_STANDARD -> mutedLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.TO_STANDARD)
        TrainStep.INSTALLED -> doneLine(TrainingIds.TRAIN_STEP_LINE, TrainingTexts.INSTALLED)
    }

    /** The line for the failure the job last reported, or null when there is none. */
    private fun failureLine(state: TrainState): Label? {
        val text = failureWord(state.failure, state.plainHttp) ?: return null
        return noticeLine(TrainingIds.TRAIN_FAILURE, text, danger = state.failure != TrainFailure.DELETE_PENDING)
    }

    /** The words of each failure. A refused download on a plain http address has its own words. */
    private fun failureWord(failure: TrainFailure, plainHttp: Boolean): String? = when (failure) {
        TrainFailure.NONE -> null
        TrainFailure.NOT_SIGNED_IN -> TrainingTexts.NOT_SIGNED_IN
        TrainFailure.NO_SERVER -> TrainingTexts.NO_SERVER
        TrainFailure.TRY_LATER -> TrainingTexts.TRY_LATER
        TrainFailure.TRAINING_FAILED -> TrainingTexts.TRAINING_FAILED
        TrainFailure.NEEDS_MORE -> TrainingTexts.NEEDS_MORE
        TrainFailure.MODEL_REFUSED -> if (plainHttp) TrainingTexts.PLAIN_HTTP_REFUSED else TrainingTexts.MODEL_REFUSED
        TrainFailure.THIS_PHONE -> TrainingTexts.NOT_SAVED
        TrainFailure.DELETE_PENDING -> TrainingTexts.DELETE_PENDING
        TrainFailure.NOT_TURNED_ON -> TrainingTexts.NOT_TURNED_ON
        TrainFailure.UPLOAD_REFUSED -> TrainingTexts.UPLOAD_REFUSED
    }
}
