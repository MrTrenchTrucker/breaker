package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The facts-to-state conversion, and the offer properties that the screens and the intent rules read.
 */
class TrainingStateTest {

    private fun recordFacts(note: Int = TrainingControl.NOTE_NONE, phrase: Int = 1): TrainingControl.RecordFacts =
        TrainingControl.RecordFacts(
            phrase = phrase, stored = 0, minimum = 10, usual = 15, most = 20, recording = false, kept = false,
            note = note, anyStored = false, canNext = false,
        )

    private fun trainFacts(step: Int = TrainingControl.STEP_IDLE, failure: Int = TrainingControl.FAIL_NONE, confirm: Int = TrainingControl.CONFIRM_NONE): TrainingControl.TrainFacts =
        TrainingControl.TrainFacts(
            wakeStored = 0, sendStored = 0, minimum = 10, step = step, failure = failure,
            plainHttp = false, usingTrained = false, anythingToDelete = false, confirm = confirm,
        )

    private fun rs(
        note: RecordNote = RecordNote.NONE,
        recording: Boolean = false,
        kept: Boolean = false,
        stored: Int = 0,
        canNext: Boolean = false,
        anyStored: Boolean = stored > 0,
    ): RecordState = RecordState(
        phrase = 1, stored = stored, minimum = 10, usual = 15, most = 20, recording = recording, kept = kept,
        note = note, anyStored = anyStored, canNext = canNext,
    )

    private fun ts(
        wake: Int = 0,
        send: Int = 0,
        step: TrainStep = TrainStep.IDLE,
        usingTrained: Boolean = false,
        anythingToDelete: Boolean = false,
        confirm: Confirm = Confirm.NONE,
    ): TrainState = TrainState(
        wakeStored = wake, sendStored = send, minimum = 10, step = step, failure = TrainFailure.NONE,
        plainHttp = false, usingTrained = usingTrained, anythingToDelete = anythingToDelete, confirm = confirm,
    )

    @Test
    fun everyNoteCodeMapsToItsOwnNoteOneToOne() {
        val pairs = listOf(
            TrainingControl.NOTE_TOO_SHORT to RecordNote.TOO_SHORT,
            TrainingControl.NOTE_TOO_LONG to RecordNote.TOO_LONG,
            TrainingControl.NOTE_SILENT to RecordNote.SILENT,
            TrainingControl.NOTE_MIC_NOT_STARTED to RecordNote.MIC_NOT_STARTED,
            TrainingControl.NOTE_MIC_TAKEN to RecordNote.MIC_TAKEN,
            TrainingControl.NOTE_MIC_PERMISSION to RecordNote.MIC_PERMISSION,
            TrainingControl.NOTE_MIC_TAKEN_MID_TAKE to RecordNote.MIC_TAKEN_MID_TAKE,
            TrainingControl.NOTE_MIC_FAILED to RecordNote.MIC_FAILED,
            TrainingControl.NOTE_NOT_SAVED to RecordNote.NOT_SAVED,
            TrainingControl.NOTE_DELETED to RecordNote.DELETED,
            TrainingControl.NOTE_DELETE_FAILED to RecordNote.DELETE_FAILED,
        )
        assertEquals(11, pairs.size)
        for ((code, note) in pairs) {
            assertEquals("note code $code", note, recordFacts(note = code).toState().note)
        }
        assertEquals(11, pairs.map { it.second }.distinct().size)
        assertEquals(RecordNote.NONE, recordFacts(note = TrainingControl.NOTE_NONE).toState().note)
    }

    @Test
    fun everyStepCodeMapsToItsOwnStepOneToOne() {
        val pairs = listOf(
            TrainingControl.STEP_CHECKING_EARLIER to TrainStep.CHECKING_EARLIER,
            TrainingControl.STEP_UPLOADING to TrainStep.UPLOADING,
            TrainingControl.STEP_QUEUED to TrainStep.QUEUED,
            TrainingControl.STEP_RUNNING to TrainStep.RUNNING,
            TrainingControl.STEP_DONE to TrainStep.DONE,
            TrainingControl.STEP_INSTALLING to TrainStep.INSTALLING,
            TrainingControl.STEP_INSTALLED to TrainStep.INSTALLED,
            TrainingControl.STEP_DELETING to TrainStep.DELETING,
            TrainingControl.STEP_TO_STANDARD to TrainStep.TO_STANDARD,
        )
        assertEquals(9, pairs.size)
        for ((code, step) in pairs) {
            assertEquals("step code $code", step, trainFacts(step = code).toState().step)
        }
        assertEquals(9, pairs.map { it.second }.distinct().size)
        assertEquals(TrainStep.IDLE, trainFacts(step = TrainingControl.STEP_IDLE).toState().step)
    }

    @Test
    fun everyFailureCodeMapsToItsOwnFailureOneToOne() {
        val pairs = listOf(
            TrainingControl.FAIL_NOT_SIGNED_IN to TrainFailure.NOT_SIGNED_IN,
            TrainingControl.FAIL_NO_SERVER to TrainFailure.NO_SERVER,
            TrainingControl.FAIL_TRY_LATER to TrainFailure.TRY_LATER,
            TrainingControl.FAIL_TRAINING_FAILED to TrainFailure.TRAINING_FAILED,
            TrainingControl.FAIL_NEEDS_MORE to TrainFailure.NEEDS_MORE,
            TrainingControl.FAIL_MODEL_REFUSED to TrainFailure.MODEL_REFUSED,
            TrainingControl.FAIL_THIS_PHONE to TrainFailure.THIS_PHONE,
            TrainingControl.FAIL_DELETE_PENDING to TrainFailure.DELETE_PENDING,
            TrainingControl.FAIL_NOT_TURNED_ON to TrainFailure.NOT_TURNED_ON,
            TrainingControl.FAIL_UPLOAD_REFUSED to TrainFailure.UPLOAD_REFUSED,
        )
        assertEquals(10, pairs.size)
        for ((code, failure) in pairs) {
            assertEquals("failure code $code", failure, trainFacts(failure = code).toState().failure)
        }
        assertEquals(10, pairs.map { it.second }.distinct().size)
        assertEquals(TrainFailure.NONE, trainFacts(failure = TrainingControl.FAIL_NONE).toState().failure)
    }

    @Test
    fun theTwoConfirmCodesMapToTheirOwnConfirmationsAndNoneToNone() {
        assertEquals(Confirm.STANDARD, trainFacts(confirm = TrainingControl.CONFIRM_STANDARD).toState().confirm)
        assertEquals(Confirm.EVERYTHING, trainFacts(confirm = TrainingControl.CONFIRM_EVERYTHING).toState().confirm)
        assertEquals(Confirm.NONE, trainFacts(confirm = TrainingControl.CONFIRM_NONE).toState().confirm)
    }

    @Test
    fun unknownCodesTakeTheSafeDefault() {
        for (code in listOf(-1, 99)) {
            assertEquals(RecordNote.NONE, recordFacts(note = code).toState().note)
            assertEquals(TrainStep.IDLE, trainFacts(step = code).toState().step)
            assertEquals(TrainFailure.NONE, trainFacts(failure = code).toState().failure)
            assertEquals(Confirm.NONE, trainFacts(confirm = code).toState().confirm)
        }
    }

    @Test
    fun phraseZeroAndOneAreTheWakePhraseAndTwoAndLargerTheSendPhrase() {
        assertEquals(1, recordFacts(phrase = 0).toState().phrase)
        assertEquals(1, recordFacts(phrase = 1).toState().phrase)
        assertEquals(2, recordFacts(phrase = 2).toState().phrase)
        assertEquals(TrainingTexts.PHRASE_1_OF_2, TrainingTexts.phraseOf(recordFacts(phrase = 0).toState().phrase))
        assertEquals(TrainingTexts.PHRASE_2_OF_2, TrainingTexts.phraseOf(recordFacts(phrase = 2).toState().phrase))
        assertEquals(TrainingTexts.PHRASE_2, TrainingTexts.phraseWord(recordFacts(phrase = 99).toState().phrase))
    }

    @Test
    fun tryAgainIsOfferedOnlyForARejectedTakeThatIsNotRecording() {
        assertTrue(rs(note = RecordNote.TOO_SHORT).tryAgainOffered)
        assertTrue(rs(note = RecordNote.TOO_LONG).tryAgainOffered)
        assertTrue(rs(note = RecordNote.SILENT).tryAgainOffered)
        assertFalse(rs(note = RecordNote.TOO_SHORT, recording = true).tryAgainOffered)
        assertFalse(rs(note = RecordNote.MIC_FAILED).tryAgainOffered)
        assertFalse(rs(note = RecordNote.NONE).tryAgainOffered)
        assertFalse(rs(note = RecordNote.DELETED).tryAgainOffered)
    }

    @Test
    fun rejectedIsTrueOnlyForTheThreeTakeRejections() {
        for (note in RecordNote.entries) {
            val expected = note == RecordNote.TOO_SHORT || note == RecordNote.TOO_LONG || note == RecordNote.SILENT
            assertEquals("rejected for $note", expected, rs(note = note).rejected)
        }
    }

    @Test
    fun theRecordControlsFollowTheirConditions() {
        assertTrue(rs(kept = true).keepOffered)
        assertFalse(rs(kept = true, recording = true).keepOffered)
        assertTrue(rs(stored = 1).deleteLastOffered)
        assertFalse(rs(stored = 0).deleteLastOffered)
        assertFalse(rs(stored = 1, recording = true).deleteLastOffered)
        assertTrue(rs(canNext = true).nextOffered)
        assertFalse(rs(canNext = true, recording = true).nextOffered)
    }

    @Test
    fun startIsEnabledOnlyWhenIdleAndBothPhrasesHaveTheMinimum() {
        assertTrue(ts(wake = 10, send = 10).startEnabled)
        assertFalse(ts(wake = 9, send = 10).startEnabled)
        assertFalse(ts(wake = 10, send = 9).startEnabled)
        assertFalse(ts(wake = 10, send = 10, step = TrainStep.UPLOADING).startEnabled)
        assertFalse(ts(wake = 0, send = 0).startEnabled)
    }

    @Test
    fun theTrainingConfirmationsFollowTheirConditions() {
        assertTrue(ts(usingTrained = true, confirm = Confirm.STANDARD).standardConfirmOpen)
        assertFalse(ts(usingTrained = false, confirm = Confirm.STANDARD).standardConfirmOpen)
        assertFalse(ts(usingTrained = true, step = TrainStep.RUNNING, confirm = Confirm.STANDARD).standardConfirmOpen)
        assertFalse(ts(usingTrained = true, confirm = Confirm.EVERYTHING).standardConfirmOpen)
        assertTrue(ts(anythingToDelete = true, confirm = Confirm.EVERYTHING).everythingConfirmOpen)
        assertFalse(ts(anythingToDelete = false, confirm = Confirm.EVERYTHING).everythingConfirmOpen)
        assertFalse(ts(anythingToDelete = true, step = TrainStep.DONE, confirm = Confirm.EVERYTHING).everythingConfirmOpen)
        assertTrue(ts(usingTrained = true).standardOffered)
        assertFalse(ts(usingTrained = true, step = TrainStep.INSTALLING).standardOffered)
        assertTrue(ts(anythingToDelete = true).deleteEverythingOffered)
        assertFalse(ts(anythingToDelete = true, step = TrainStep.INSTALLED).deleteEverythingOffered)
    }
}
