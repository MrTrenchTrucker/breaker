package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl

/** The ids of the two training screens' nodes. The title bar ids come from titleBar with the screen prefix. */
internal object TrainingIds {
    const val RECORD_SCREEN = "training.record"
    const val RECORD_GAP_HEAD = "training.record.gap.head"
    const val RECORD_TEXT = "training.record.text"
    const val RECORD_HEADING = "training.record.heading"
    const val RECORD_PHRASE_OF = "training.record.phraseof"
    const val RECORD_SAY = "training.record.say"
    const val RECORD_PHRASE = "training.record.phrase"
    const val RECORD_SURROUNDINGS = "training.record.surroundings"
    const val RECORD_COUNT = "training.record.count"
    const val RECORD_EXTRA = "training.record.extra"
    const val RECORD_GAP_MIC = "training.record.gap.mic"
    const val RECORD_MIC = "training.record.mic"
    const val RECORD_GAP_WORD = "training.record.gap.word"
    const val RECORD_WORDS = "training.record.words"
    const val RECORD_MIC_WORD = "training.record.micword"
    const val RECORD_LIMIT = "training.record.limit"
    const val RECORD_RECORDING = "training.record.recording"
    const val RECORD_NOTE = "training.record.note"
    const val RECORD_GAP_BUTTONS = "training.record.gap.buttons"
    const val RECORD_BUTTONS = "training.record.buttons"
    const val RECORD_TRY_AGAIN = "training.record.tryagain"
    const val RECORD_KEEP = "training.record.keep"
    const val RECORD_DELETE_LAST = "training.record.deletelast"
    const val RECORD_NEXT = "training.record.next"
    const val RECORD_EMPTY = "training.record.empty"
    const val RECORD_LEAVE = "training.record.leave"
    const val RECORD_STRIPE = "training.record.stripe"

    const val TRAIN_SCREEN = "training.train"
    const val TRAIN_GAP_HEAD = "training.train.gap.head"
    const val TRAIN_TEXT = "training.train.text"
    const val TRAIN_HEADING = "training.train.heading"
    const val TRAIN_USING = "training.train.using"
    const val TRAIN_GAP_BODY = "training.train.gap.body"
    const val TRAIN_STATUS = "training.train.status"
    const val TRAIN_NOT_ENOUGH = "training.train.notenough"
    const val TRAIN_START = "training.train.start"
    const val TRAIN_START_NOTE = "training.train.startnote"
    const val TRAIN_PLAIN_HTTP = "training.train.plainhttp"
    const val TRAIN_STEP_LINE = "training.train.step"
    const val TRAIN_PROGRESS = "training.train.progress"
    const val TRAIN_MARK = "training.train.mark"
    const val TRAIN_FAILURE = "training.train.failure"
    const val TRAIN_PRIVACY = "training.train.privacy"
    const val TRAIN_GAP_CONTROLS = "training.train.gap.controls"
    const val TRAIN_CONTROLS = "training.train.controls"
    const val TRAIN_AGAIN = "training.train.again"
    const val TRAIN_STANDARD = "training.train.standard"
    const val TRAIN_EVERYTHING = "training.train.everything"
    const val TRAIN_CONFIRM_BLOCK = "training.train.confirm.block"
    const val TRAIN_CONFIRM_QUESTION = "training.train.confirm.question"
    const val TRAIN_CONFIRM_NOTE = "training.train.confirm.note"
    const val TRAIN_CONFIRM_YES = "training.train.confirm.yes"
    const val TRAIN_CONFIRM_CANCEL = "training.train.confirm.cancel"
    const val TRAIN_STRIPE = "training.train.stripe"
}

/**
 * The action names the training screens carry in their intents. OPEN is the Settings entry's
 * action; the others are the public action names of [TrainingControl].
 */
internal object TrainingActions {
    /** The Settings entry that opens the training screens. */
    const val OPEN = "training-open"
    const val TRY_AGAIN = TrainingControl.ACTION_TRY_AGAIN
    const val KEEP = TrainingControl.ACTION_KEEP
    const val DELETE_LAST = TrainingControl.ACTION_DELETE_LAST
    const val NEXT = TrainingControl.ACTION_NEXT
    const val CANCEL = TrainingControl.ACTION_CANCEL
    const val START = TrainingControl.ACTION_START
    const val STANDARD = TrainingControl.ACTION_STANDARD
    const val STANDARD_YES = TrainingControl.ACTION_STANDARD_YES
    const val EVERYTHING = TrainingControl.ACTION_EVERYTHING
    const val EVERYTHING_YES = TrainingControl.ACTION_EVERYTHING_YES
    const val AGAIN = TrainingControl.ACTION_AGAIN
    const val AGAIN_YES = TrainingControl.ACTION_AGAIN_YES
}
