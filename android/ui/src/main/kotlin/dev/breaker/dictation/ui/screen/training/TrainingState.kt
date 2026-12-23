package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl

/** What the recording page says about the last take. */
internal enum class RecordNote {
    NONE, TOO_SHORT, TOO_LONG, SILENT, MIC_NOT_STARTED, MIC_TAKEN, MIC_PERMISSION,
    MIC_TAKEN_MID_TAKE, MIC_FAILED, NOT_SAVED, DELETED, DELETE_FAILED,
}

/** Where the training job is. */
internal enum class TrainStep { IDLE, CHECKING_EARLIER, UPLOADING, QUEUED, RUNNING, DONE, INSTALLING, INSTALLED, DELETING, TO_STANDARD }

/** The failure the training page shows, one per failure line. */
internal enum class TrainFailure {
    NONE, NOT_SIGNED_IN, NO_SERVER, TRY_LATER, TRAINING_FAILED, NEEDS_MORE,
    MODEL_REFUSED, THIS_PHONE, DELETE_PENDING, NOT_TURNED_ON, UPLOAD_REFUSED,
}

/** Which confirmation block is open on the training page. */
internal enum class Confirm { NONE, STANDARD, EVERYTHING, AGAIN }

/**
 * The recording page as the screen draws it. The conditions that decide which
 * control is offered are properties here, so the screen and the intent rule read
 * the same answer.
 */
internal data class RecordState(
    val phrase: Int,
    val stored: Int,
    val minimum: Int,
    val usual: Int,
    val most: Int,
    val recording: Boolean,
    val kept: Boolean,
    val note: RecordNote,
    val anyStored: Boolean,
    val canNext: Boolean,
    val onPhone: Int = stored,
    val minSeconds: Float = TrainingControl.NO_LIMIT_SECONDS,
    val maxSeconds: Float = TrainingControl.NO_LIMIT_SECONDS,
) {
    /** The take was judged and rejected; the note names the reason. */
    val rejected: Boolean
        get() = note == RecordNote.TOO_SHORT || note == RecordNote.TOO_LONG || note == RecordNote.SILENT

    /** Try again is offered for a rejected take, while no take runs. */
    val tryAgainOffered: Boolean get() = rejected && !recording

    /** Keep is offered for a kept take, while no take runs. */
    val keepOffered: Boolean get() = kept && !recording

    /** Delete last is offered while a recording of this phrase is kept on the phone and no take runs. */
    val deleteLastOffered: Boolean get() = onPhone > 0 && !recording

    /** The sent line is said while this phrase has recordings and none is kept on the phone, and no take runs. */
    val sentToServerOffered: Boolean get() = stored > 0 && onPhone == 0 && !recording

    /** Next phrase or Done recording is offered when canNext is set and no take runs. The app sets canNext from the stored count against its minimum (TrainingFacts.kt, recordFactsOf); this page does not compare counts. */
    val nextOffered: Boolean get() = canNext && !recording
}

/** The training page as the screen draws it. */
internal data class TrainState(
    val wakeStored: Int,
    val sendStored: Int,
    val minimum: Int,
    val step: TrainStep,
    val failure: TrainFailure,
    val plainHttp: Boolean,
    val usingTrained: Boolean,
    val anythingToDelete: Boolean,
    val confirm: Confirm,
) {
    /** Both phrases have at least the minimum. */
    val bothEnough: Boolean get() = wakeStored >= minimum && sendStored >= minimum

    /** The start control is drawn while the job is idle. */
    val startOffered: Boolean get() = step == TrainStep.IDLE

    /** The start control takes a tap only when both phrases have the minimum. */
    val startEnabled: Boolean get() = startOffered && bothEnough

    /** The progress bar is drawn while the job is queued or running. */
    val progressOffered: Boolean get() = step == TrainStep.QUEUED || step == TrainStep.RUNNING

    /** The green check is drawn once the job is done, and while its model is installed. */
    val markOffered: Boolean get() = step == TrainStep.DONE || step == TrainStep.INSTALLED

    private val standardPossible: Boolean get() = usingTrained && step == TrainStep.IDLE

    /** The use-standard control is drawn while a trained model is installed and the job is idle, until its confirmation opens. */
    val standardOffered: Boolean get() = standardPossible && confirm != Confirm.STANDARD

    /** The use-standard confirmation is open. */
    val standardConfirmOpen: Boolean get() = standardPossible && confirm == Confirm.STANDARD

    private val everythingPossible: Boolean get() = anythingToDelete && step == TrainStep.IDLE

    /** The delete-everything control is drawn while something can be deleted and the job is idle, until its confirmation opens. */
    val deleteEverythingOffered: Boolean get() = everythingPossible && confirm != Confirm.EVERYTHING

    /** The delete-everything confirmation is open. */
    val everythingConfirmOpen: Boolean get() = everythingPossible && confirm == Confirm.EVERYTHING

    private val againPossible: Boolean
        get() = step == TrainStep.DONE || step == TrainStep.INSTALLED || (step == TrainStep.IDLE && usingTrained)

    /**
     * The train-again control is drawn once the job is done or installed, and while it is idle with a trained model,
     * until its confirmation opens.
     */
    val againOffered: Boolean get() = againPossible && confirm != Confirm.AGAIN

    /** The train-again confirmation is open. */
    val againConfirmOpen: Boolean get() = againPossible && confirm == Confirm.AGAIN

    /** One of the three confirmations is open. */
    val questionOpen: Boolean get() = standardConfirmOpen || everythingConfirmOpen || againConfirmOpen
}

/** Whether [shown] opens a question that [before], the page drawn before it, does not show. A redraw of the same question opens none. */
internal fun opensQuestion(before: TrainState?, shown: TrainState): Boolean =
    shown.questionOpen && (before == null || !before.questionOpen || before.confirm != shown.confirm)

/** The recording facts as the page state; a phrase number of 1 or less is the wake phrase, a larger one is the send phrase. */
internal fun TrainingControl.RecordFacts.toState(): RecordState = RecordState(
    phrase = if (phrase > 1) phrase else 1,
    stored = stored,
    minimum = minimum,
    usual = usual,
    most = most,
    recording = recording,
    kept = kept,
    note = noteOf(note),
    anyStored = anyStored,
    canNext = canNext,
    onPhone = onPhone,
    minSeconds = minSeconds,
    maxSeconds = maxSeconds,
)

/** The training facts as the page state; unknown codes take the safe default. */
internal fun TrainingControl.TrainFacts.toState(): TrainState = TrainState(
    wakeStored = wakeStored,
    sendStored = sendStored,
    minimum = minimum,
    step = stepOf(step),
    failure = failureOf(failure),
    plainHttp = plainHttp,
    usingTrained = usingTrained,
    anythingToDelete = anythingToDelete,
    confirm = confirmOf(confirm),
)

private fun noteOf(code: Int): RecordNote = when (code) {
    TrainingControl.NOTE_TOO_SHORT -> RecordNote.TOO_SHORT
    TrainingControl.NOTE_TOO_LONG -> RecordNote.TOO_LONG
    TrainingControl.NOTE_SILENT -> RecordNote.SILENT
    TrainingControl.NOTE_MIC_NOT_STARTED -> RecordNote.MIC_NOT_STARTED
    TrainingControl.NOTE_MIC_TAKEN -> RecordNote.MIC_TAKEN
    TrainingControl.NOTE_MIC_PERMISSION -> RecordNote.MIC_PERMISSION
    TrainingControl.NOTE_MIC_TAKEN_MID_TAKE -> RecordNote.MIC_TAKEN_MID_TAKE
    TrainingControl.NOTE_MIC_FAILED -> RecordNote.MIC_FAILED
    TrainingControl.NOTE_NOT_SAVED -> RecordNote.NOT_SAVED
    TrainingControl.NOTE_DELETED -> RecordNote.DELETED
    TrainingControl.NOTE_DELETE_FAILED -> RecordNote.DELETE_FAILED
    else -> RecordNote.NONE
}

private fun stepOf(code: Int): TrainStep = when (code) {
    TrainingControl.STEP_CHECKING_EARLIER -> TrainStep.CHECKING_EARLIER
    TrainingControl.STEP_UPLOADING -> TrainStep.UPLOADING
    TrainingControl.STEP_QUEUED -> TrainStep.QUEUED
    TrainingControl.STEP_RUNNING -> TrainStep.RUNNING
    TrainingControl.STEP_DONE -> TrainStep.DONE
    TrainingControl.STEP_INSTALLING -> TrainStep.INSTALLING
    TrainingControl.STEP_INSTALLED -> TrainStep.INSTALLED
    TrainingControl.STEP_DELETING -> TrainStep.DELETING
    TrainingControl.STEP_TO_STANDARD -> TrainStep.TO_STANDARD
    else -> TrainStep.IDLE
}

private fun failureOf(code: Int): TrainFailure = when (code) {
    TrainingControl.FAIL_NOT_SIGNED_IN -> TrainFailure.NOT_SIGNED_IN
    TrainingControl.FAIL_NO_SERVER -> TrainFailure.NO_SERVER
    TrainingControl.FAIL_TRY_LATER -> TrainFailure.TRY_LATER
    TrainingControl.FAIL_TRAINING_FAILED -> TrainFailure.TRAINING_FAILED
    TrainingControl.FAIL_NEEDS_MORE -> TrainFailure.NEEDS_MORE
    TrainingControl.FAIL_MODEL_REFUSED -> TrainFailure.MODEL_REFUSED
    TrainingControl.FAIL_THIS_PHONE -> TrainFailure.THIS_PHONE
    TrainingControl.FAIL_DELETE_PENDING -> TrainFailure.DELETE_PENDING
    TrainingControl.FAIL_NOT_TURNED_ON -> TrainFailure.NOT_TURNED_ON
    TrainingControl.FAIL_UPLOAD_REFUSED -> TrainFailure.UPLOAD_REFUSED
    else -> TrainFailure.NONE
}

private fun confirmOf(code: Int): Confirm = when (code) {
    TrainingControl.CONFIRM_STANDARD -> Confirm.STANDARD
    TrainingControl.CONFIRM_EVERYTHING -> Confirm.EVERYTHING
    TrainingControl.CONFIRM_AGAIN -> Confirm.AGAIN
    else -> Confirm.NONE
}
