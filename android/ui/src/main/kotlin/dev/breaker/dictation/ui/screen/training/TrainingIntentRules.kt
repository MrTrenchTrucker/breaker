package dev.breaker.dictation.ui.screen.training

/**
 * Which actions the training pages accept. An action is accepted only when the page, in the
 * state it is in, offers the control that action belongs to, so a tap the page could not have
 * drawn is ignored. Each answer is the same property the screen reads when it draws the control.
 */
internal object TrainingIntentRules {

    /** True when the recording page in [state] offers the control that [action] names. */
    fun acceptsRecord(action: String, state: RecordState): Boolean = when (action) {
        TrainingActions.TRY_AGAIN -> state.tryAgainOffered
        TrainingActions.KEEP -> state.keepOffered
        TrainingActions.DELETE_LAST -> state.deleteLastOffered
        TrainingActions.NEXT -> state.nextOffered
        else -> false
    }

    /** True when the training page in [state] offers the control that [action] names. */
    fun acceptsTrain(action: String, state: TrainState): Boolean = when (action) {
        TrainingActions.START -> state.startEnabled
        TrainingActions.AGAIN -> state.againOffered
        TrainingActions.AGAIN_YES -> state.againConfirmOpen
        TrainingActions.STANDARD -> state.standardOffered
        TrainingActions.STANDARD_YES -> state.standardConfirmOpen
        TrainingActions.EVERYTHING -> state.deleteEverythingOffered
        TrainingActions.EVERYTHING_YES -> state.everythingConfirmOpen
        TrainingActions.CANCEL -> state.standardConfirmOpen || state.everythingConfirmOpen || state.againConfirmOpen
        else -> false
    }
}
