package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.RecorderBounds
import dev.breaker.dictation.training.client.SampleCounts
import dev.breaker.dictation.ui.TrainingControl

/** The stored counts of the two phrases, and whether a trained model is installed. */
internal class TrainingCounts(
    val wake: Int,
    val send: Int,
    val trained: Boolean,
    /** Wake recordings kept on the phone and not sent; all of [wake] unless given. */
    val wakeOnPhone: Int = wake,
    /** Send recordings kept on the phone and not sent; all of [send] unless given. */
    val sendOnPhone: Int = send,
)

/** The phrase recorded on page [phrase]: the send phrase on page two, else the wake phrase. */
internal fun kindOf(phrase: Int): PhraseKind = if (phrase == 2) PhraseKind.SEND else PhraseKind.WAKE

/** The facts of the recording page for [phrase]: the phrase's own count, the take and the note. */
internal fun recordFactsOf(
    phrase: Int,
    counts: TrainingCounts,
    recording: Boolean,
    kept: Boolean,
    note: Int,
): TrainingControl.RecordFacts {
    val stored: Int = if (phrase == 1) counts.wake else counts.send
    return TrainingControl.RecordFacts(
        phrase = phrase,
        stored = stored,
        minimum = SampleCounts.MIN_PER_PHRASE,
        usual = SampleCounts.DEFAULT_PER_PHRASE,
        most = SampleCounts.MAX_PER_PHRASE,
        recording = recording,
        kept = kept,
        note = note,
        anyStored = counts.wake + counts.send > 0,
        canNext = stored >= SampleCounts.MIN_PER_PHRASE,
        onPhone = if (phrase == 1) counts.wakeOnPhone else counts.sendOnPhone,
        minSeconds = RecorderBounds.MIN_SECONDS,
        maxSeconds = RecorderBounds.MAX_SECONDS,
    )
}

/** The facts of the training page: both counts, the step, the failure, the confirmation and the address kind. */
internal fun trainFactsOf(
    counts: TrainingCounts,
    step: Int,
    failure: Int,
    plainHttp: Boolean,
    confirm: Int,
): TrainingControl.TrainFacts = TrainingControl.TrainFacts(
    wakeStored = counts.wake,
    sendStored = counts.send,
    minimum = SampleCounts.MIN_PER_PHRASE,
    step = step,
    failure = failure,
    plainHttp = plainHttp,
    usingTrained = counts.trained,
    anythingToDelete = counts.wake + counts.send > 0 || counts.trained,
    confirm = confirm,
)
