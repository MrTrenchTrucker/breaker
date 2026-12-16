package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.PhraseModel
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.training.client.DeleteResult
import dev.breaker.dictation.training.client.FetchRefusal
import dev.breaker.dictation.training.client.FetchResult
import dev.breaker.dictation.training.client.FinishResult
import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.KindProgress
import dev.breaker.dictation.training.client.PollResult
import dev.breaker.dictation.training.client.RejectReason
import dev.breaker.dictation.training.client.StartResult
import dev.breaker.dictation.training.client.TrainingFailure
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every row of the answer-to-page mappings in TrainingOutcomes.kt. The expected values are the named constants of
 * TrainingControl, written here by hand, so a changed mapping is red on the row that changed.
 */
class TrainingOutcomesTest {

    /** The failure a plain training failure shows (trainingFailureConstant), one row per value. */
    private val plainRows: List<Pair<TrainingFailure, Int>> = listOf(
        TrainingFailure.NOT_SIGNED_IN to TrainingControl.FAIL_NOT_SIGNED_IN,
        TrainingFailure.NO_SERVER to TrainingControl.FAIL_NO_SERVER,
        TrainingFailure.REFUSED to TrainingControl.FAIL_MODEL_REFUSED,
        TrainingFailure.TOO_LARGE to TrainingControl.FAIL_THIS_PHONE,
        TrainingFailure.NETWORK to TrainingControl.FAIL_TRY_LATER,
        TrainingFailure.UNAVAILABLE to TrainingControl.FAIL_TRY_LATER,
    )

    private val uploadRows: List<Pair<TrainingFailure, Int>> = listOf(
        TrainingFailure.NOT_SIGNED_IN to TrainingControl.FAIL_NOT_SIGNED_IN,
        TrainingFailure.NO_SERVER to TrainingControl.FAIL_NO_SERVER,
        TrainingFailure.REFUSED to TrainingControl.FAIL_UPLOAD_REFUSED,
        TrainingFailure.TOO_LARGE to TrainingControl.FAIL_UPLOAD_REFUSED,
        TrainingFailure.NETWORK to TrainingControl.FAIL_TRY_LATER,
        TrainingFailure.UNAVAILABLE to TrainingControl.FAIL_TRY_LATER,
    )

    /** The failure a downloaded model's failure shows (downloadFailureConstant): a refused or too large model is the model-refused line. */
    private val downloadRows: List<Pair<TrainingFailure, Int>> = listOf(
        TrainingFailure.NOT_SIGNED_IN to TrainingControl.FAIL_NOT_SIGNED_IN,
        TrainingFailure.NO_SERVER to TrainingControl.FAIL_NO_SERVER,
        TrainingFailure.REFUSED to TrainingControl.FAIL_MODEL_REFUSED,
        TrainingFailure.TOO_LARGE to TrainingControl.FAIL_MODEL_REFUSED,
        TrainingFailure.NETWORK to TrainingControl.FAIL_TRY_LATER,
        TrainingFailure.UNAVAILABLE to TrainingControl.FAIL_TRY_LATER,
    )

    private fun model(): TrainedPhraseModel = TrainedPhraseModel(
        PhraseKind.WAKE,
        PhraseModel(PhraseKind.WAKE, ByteArray(1) { 1.toByte() }, "abc"),
        10,
    )

    private fun outcome(step: Int, failure: Int): TrainingOutcome = TrainingOutcome(step, failure)

    @Test
    fun `the plain failure rows cover every training failure once`() {
        assertEquals("app: the plain failure table does not list every training failure", TrainingFailure.entries.size, plainRows.map { it.first }.toSet().size)
        assertEquals("app: the plain failure table is empty", TrainingFailure.entries.size, plainRows.size)
        for ((failure, expected) in plainRows) {
            assertEquals("app: trainingFailureConstant($failure)", expected, trainingFailureConstant(failure))
        }
    }

    @Test
    fun `the download failure rows cover every training failure once`() {
        assertEquals("app: the download failure table does not list every training failure", TrainingFailure.entries.size, downloadRows.map { it.first }.toSet().size)
        for ((failure, expected) in downloadRows) {
            assertEquals("app: downloadFailureConstant($failure)", expected, downloadFailureConstant(failure))
        }
    }

    @Test
    fun `the upload failure rows cover every training failure once`() {
        assertEquals("app: the upload failure table does not list every training failure", TrainingFailure.entries.size, uploadRows.map { it.first }.toSet().size)
        for ((failure, expected) in uploadRows) {
            assertEquals("app: uploadFailureConstant($failure)", expected, uploadFailureConstant(failure))
        }
    }

    @Test
    fun `a kept take and a take that reached the limit show no note`() {
        assertEquals("app: a kept take shows a note", TrainingControl.NOTE_NONE, noteOfFinish(FinishResult.Kept(PhraseKind.WAKE, "s1", KindProgress(PhraseKind.WAKE, 1))))
        assertEquals("app: a take at the limit shows a note", TrainingControl.NOTE_NONE, noteOfFinish(FinishResult.AtLimit))
    }

    @Test
    fun `a rejected take shows the note of its reason, one row per reason`() {
        assertEquals("app: TOO_SHORT", TrainingControl.NOTE_TOO_SHORT, noteOfFinish(FinishResult.Rejected(RejectReason.TOO_SHORT)))
        assertEquals("app: TOO_LONG", TrainingControl.NOTE_TOO_LONG, noteOfFinish(FinishResult.Rejected(RejectReason.TOO_LONG)))
        assertEquals("app: SILENT", TrainingControl.NOTE_SILENT, noteOfFinish(FinishResult.Rejected(RejectReason.SILENT)))
        assertEquals("app: NOT_RECORDING", TrainingControl.NOTE_NONE, noteOfFinish(FinishResult.Rejected(RejectReason.NOT_RECORDING)))
        for (reason in RejectReason.entries) {
            assertEquals("app: noteOfFinish and noteOfReject disagree for $reason", noteOfReject(reason), noteOfFinish(FinishResult.Rejected(reason)))
        }
    }

    @Test
    fun `a take that could not be stored and no answer both show not saved`() {
        assertEquals("app: a take that could not be stored", TrainingControl.NOTE_NOT_SAVED, noteOfFinish(FinishResult.StoreFailed))
        assertEquals("app: no answer", TrainingControl.NOTE_NOT_SAVED, noteOfFinish(null))
    }

    @Test
    fun `a started job shows queued with no failure`() {
        assertEquals("app: Started(1)", outcome(TrainingControl.STEP_QUEUED, TrainingControl.FAIL_NONE), startOutcomeOf(StartResult.Started(1)))
        assertEquals("app: Started(0)", outcome(TrainingControl.STEP_QUEUED, TrainingControl.FAIL_NONE), startOutcomeOf(StartResult.Started(0)))
        assertEquals("app: Started has a failure", TrainingControl.FAIL_NONE, startFailureOf(StartResult.Started(3)))
    }

    @Test
    fun `each start answer that is not a start shows idle with its failure`() {
        assertEquals("app: TooFewSamples", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NEEDS_MORE),
            startOutcomeOf(StartResult.TooFewSamples(PhraseKind.SEND, 9, 10)))
        assertEquals("app: SampleTooLarge", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_THIS_PHONE),
            startOutcomeOf(StartResult.SampleTooLarge(PhraseKind.WAKE, "s1")))
        assertEquals("app: StoreFailed", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_THIS_PHONE),
            startOutcomeOf(StartResult.StoreFailed))
        assertEquals("app: JobNotSaved", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_THIS_PHONE),
            startOutcomeOf(StartResult.JobNotSaved))
        assertEquals("app: ServerDeletePending", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_DELETE_PENDING),
            startOutcomeOf(StartResult.ServerDeletePending(TrainingFailure.REFUSED)))
    }

    @Test
    fun `an upload that failed, a start that was not offered and a job not started show the failure of their reason, one row per failure`() {
        for ((failure, expected) in uploadRows) {
            assertEquals("app: UploadFailed($failure)", expected, startFailureOf(StartResult.UploadFailed(failure)))
            assertEquals("app: startOutcomeOf UploadFailed($failure) is not idle", TrainingControl.STEP_IDLE, startOutcomeOf(StartResult.UploadFailed(failure)).step)
        }
        for ((failure, expected) in plainRows) {
            assertEquals("app: NotOffered($failure)", expected, startFailureOf(StartResult.NotOffered(failure)))
            assertEquals("app: JobNotStarted($failure)", expected, startFailureOf(StartResult.JobNotStarted(failure)))
        }
    }

    /** The name of each start answer. The sealed `when` has no else branch, so a new answer stops this file compiling. */
    private fun nameOfStart(answer: StartResult): String = when (answer) {
        is StartResult.Started -> "Started"
        is StartResult.TooFewSamples -> "TooFewSamples"
        is StartResult.SampleTooLarge -> "SampleTooLarge"
        is StartResult.StoreFailed -> "StoreFailed"
        is StartResult.UploadFailed -> "UploadFailed"
        is StartResult.NotOffered -> "NotOffered"
        is StartResult.ServerDeletePending -> "ServerDeletePending"
        is StartResult.JobNotStarted -> "JobNotStarted"
        is StartResult.JobNotSaved -> "JobNotSaved"
    }

    @Test
    fun `the nine start answers are all named here and each one has a row above`() {
        val answers = listOf<StartResult>(
            StartResult.Started(1),
            StartResult.TooFewSamples(PhraseKind.WAKE, 0, 10),
            StartResult.SampleTooLarge(PhraseKind.WAKE, "s"),
            StartResult.StoreFailed,
            StartResult.UploadFailed(TrainingFailure.NETWORK),
            StartResult.NotOffered(TrainingFailure.NO_SERVER),
            StartResult.ServerDeletePending(TrainingFailure.NETWORK),
            StartResult.JobNotStarted(TrainingFailure.NETWORK),
            StartResult.JobNotSaved,
        )
        assertEquals("app: the start answer table has the wrong size", 9, answers.map { nameOfStart(it) }.toSet().size)
        val expected: List<TrainingOutcome> = listOf(
            outcome(TrainingControl.STEP_QUEUED, TrainingControl.FAIL_NONE),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NEEDS_MORE),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_THIS_PHONE),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_THIS_PHONE),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_TRY_LATER),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NO_SERVER),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_DELETE_PENDING),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_TRY_LATER),
            outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_THIS_PHONE),
        )
        for (index in answers.indices) {
            assertEquals("app: the start answer at row $index does not map to its row", expected[index], startOutcomeOf(answers[index]))
        }
    }

    @Test
    fun `a poll that is queued or running shows that step with no failure`() {
        assertEquals("app: a queued job", outcome(TrainingControl.STEP_QUEUED, TrainingControl.FAIL_NONE), pollOutcomeOf(PollResult.InProgress(false)))
        assertEquals("app: a running job", outcome(TrainingControl.STEP_RUNNING, TrainingControl.FAIL_NONE), pollOutcomeOf(PollResult.InProgress(true)))
    }

    @Test
    fun `a poll that is ready shows done, a job with no saved id shows idle with no failure`() {
        assertEquals("app: a ready job", outcome(TrainingControl.STEP_DONE, TrainingControl.FAIL_NONE), pollOutcomeOf(PollResult.Ready))
        assertEquals("app: no job", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE), pollOutcomeOf(PollResult.NoJob))
    }

    @Test
    fun `a job that failed shows needs more for too few samples and training failed for a training error`() {
        assertEquals("app: TOO_FEW_SAMPLES", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NEEDS_MORE),
            pollOutcomeOf(PollResult.JobFailed(JobFailure.TOO_FEW_SAMPLES)))
        assertEquals("app: TRAINING_ERROR", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_TRAINING_FAILED),
            pollOutcomeOf(PollResult.JobFailed(JobFailure.TRAINING_ERROR)))
    }

    @Test
    fun `a poll that failed shows the failure of its reason, one row per failure`() {
        for ((failure, expected) in plainRows) {
            assertEquals("app: Failed($failure)", outcome(TrainingControl.STEP_IDLE, expected), pollOutcomeOf(PollResult.Failed(failure)))
        }
    }

    @Test
    fun `a download that failed shows its failure, a refused or too large model shows model refused`() {
        for ((failure, expected) in downloadRows) {
            assertEquals("app: fetch Failed($failure)", outcome(TrainingControl.STEP_IDLE, expected), fetchOutcomeOf(FetchResult.Failed(failure)))
        }
    }

    @Test
    fun `a download that failed a check shows model refused for every refusal`() {
        for (refusal in FetchRefusal.entries) {
            assertEquals("app: Refused($refusal)", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_MODEL_REFUSED),
                fetchOutcomeOf(FetchResult.Refused(refusal)))
        }
    }

    @Test
    fun `a model that passed every check and a job with no id both show idle with no failure`() {
        assertEquals("app: a ready model", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE), fetchOutcomeOf(FetchResult.Ready(model())))
        assertEquals("app: no job", outcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE), fetchOutcomeOf(FetchResult.NoJob))
    }

    @Test
    fun `the delete everything failure is the server failure, then this phone, then the model, in every combination`() {
        val trainings: List<DeleteResult?> = buildList<DeleteResult?> {
            add(null)
            add(DeleteResult.Done)
            for (failure in TrainingFailure.entries) add(DeleteResult.ServerDeletePending(failure))
            add(DeleteResult.LocalFailed(null))
            for (failure in TrainingFailure.entries) add(DeleteResult.LocalFailed(failure))
        }
        var rows = 0
        for (training in trainings) {
            for (removal in UserModelRemoval.entries) {
                val expected: Int = expectedEverything(training, removal)
                assertEquals("app: everythingFailureOf($training, $removal)", expected, everythingFailureOf(EverythingDeleted(training, removal)))
                rows += 1
            }
        }
        assertEquals("app: the delete everything table has the wrong number of rows", 3 * (2 + TrainingFailure.entries.size * 2 + 1), rows)
    }

    /** The answer written out by hand for one row: the server failure comes first, then the phone, then the model. */
    private fun expectedEverything(training: DeleteResult?, removal: UserModelRemoval): Int = when {
        training is DeleteResult.ServerDeletePending -> TrainingControl.FAIL_DELETE_PENDING
        training is DeleteResult.LocalFailed -> TrainingControl.FAIL_THIS_PHONE
        removal == UserModelRemoval.BUSY -> TrainingControl.FAIL_NOT_TURNED_ON
        removal == UserModelRemoval.FAILED -> TrainingControl.FAIL_THIS_PHONE
        else -> TrainingControl.FAIL_NONE
    }
}
