package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.training.client.DeleteResult
import dev.breaker.dictation.training.client.FetchResult
import dev.breaker.dictation.training.client.FinishResult
import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.PollResult
import dev.breaker.dictation.training.client.RejectReason
import dev.breaker.dictation.training.client.StartResult
import dev.breaker.dictation.training.client.TrainingFailure
import dev.breaker.dictation.ui.TrainingControl
import java.net.URI
import java.net.URISyntaxException

/** The step to show and the failure to show with it. */
internal data class TrainingOutcome(val step: Int, val failure: Int)

/** The note the recording page shows for the answer of one take. */
internal fun noteOfFinish(finished: FinishResult?): Int = when (finished) {
    is FinishResult.Kept, is FinishResult.AtLimit -> TrainingControl.NOTE_NONE
    is FinishResult.Rejected -> noteOfReject(finished.reason)
    else -> TrainingControl.NOTE_NOT_SAVED
}

/** The note for a take the phone judged unusable. */
internal fun noteOfReject(reason: RejectReason): Int = when (reason) {
    RejectReason.TOO_SHORT -> TrainingControl.NOTE_TOO_SHORT
    RejectReason.TOO_LONG -> TrainingControl.NOTE_TOO_LONG
    RejectReason.SILENT -> TrainingControl.NOTE_SILENT
    RejectReason.NOT_RECORDING -> TrainingControl.NOTE_NONE
}

/** The note for a take that could not start: the microphone held by another app, the permission missing, or the device. */
internal fun noteOfStartFailure(failure: Throwable?): Int = when ((failure as? MicSourceException)?.reason) {
    MicSourceException.Reason.IN_USE_AT_OPEN -> TrainingControl.NOTE_MIC_TAKEN
    MicSourceException.Reason.PERMISSION_DENIED -> TrainingControl.NOTE_MIC_PERMISSION
    else -> TrainingControl.NOTE_MIC_NOT_STARTED
}

/** The note for a take that ended badly: null when it ended cleanly, the taken line when another app took it, else the failed line. */
internal fun noteOfEndFailure(failure: Throwable?): Int? = when {
    failure == null -> null
    (failure as? MicSourceException)?.reason == MicSourceException.Reason.MICROPHONE_TAKEN -> TrainingControl.NOTE_MIC_TAKEN_MID_TAKE
    else -> TrainingControl.NOTE_MIC_FAILED
}

/** The step and failure a start answer shows. */
internal fun startOutcomeOf(started: StartResult): TrainingOutcome = when (started) {
    is StartResult.Started -> TrainingOutcome(TrainingControl.STEP_QUEUED, TrainingControl.FAIL_NONE)
    else -> TrainingOutcome(TrainingControl.STEP_IDLE, startFailureOf(started))
}

/** The failure a start answer shows, or FAIL_NONE when the training started. */
internal fun startFailureOf(started: StartResult): Int = when (started) {
    is StartResult.Started -> TrainingControl.FAIL_NONE
    is StartResult.TooFewSamples -> TrainingControl.FAIL_NEEDS_MORE
    is StartResult.SampleTooLarge, is StartResult.StoreFailed, is StartResult.JobNotSaved -> TrainingControl.FAIL_THIS_PHONE
    is StartResult.ServerDeletePending -> TrainingControl.FAIL_DELETE_PENDING
    is StartResult.UploadFailed -> uploadFailureConstant(started.failure)
    is StartResult.NotOffered -> trainingFailureConstant(started.reason)
    is StartResult.JobNotStarted -> trainingFailureConstant(started.failure)
}

/** The step and failure a poll answer shows. A ready job is fetched by the caller, so Ready shows DONE here. */
internal fun pollOutcomeOf(polled: PollResult): TrainingOutcome = when (polled) {
    is PollResult.InProgress -> TrainingOutcome(if (polled.running) TrainingControl.STEP_RUNNING else TrainingControl.STEP_QUEUED, TrainingControl.FAIL_NONE)
    is PollResult.Ready -> TrainingOutcome(TrainingControl.STEP_DONE, TrainingControl.FAIL_NONE)
    is PollResult.JobFailed -> TrainingOutcome(TrainingControl.STEP_IDLE, failedJobConstant(polled.code))
    is PollResult.Failed -> TrainingOutcome(TrainingControl.STEP_IDLE, trainingFailureConstant(polled.failure))
    is PollResult.NoJob -> TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE)
}

private fun failedJobConstant(code: JobFailure): Int =
    if (code == JobFailure.TOO_FEW_SAMPLES) TrainingControl.FAIL_NEEDS_MORE else TrainingControl.FAIL_TRAINING_FAILED

/** The step and failure a fetch answer shows, when the model was not ready to install. */
internal fun fetchOutcomeOf(fetched: FetchResult): TrainingOutcome = when (fetched) {
    is FetchResult.Failed -> TrainingOutcome(TrainingControl.STEP_IDLE, downloadFailureConstant(fetched.failure))
    is FetchResult.Refused -> TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_MODEL_REFUSED)
    is FetchResult.Ready -> TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE)
    is FetchResult.NoJob -> TrainingOutcome(TrainingControl.STEP_IDLE, TrainingControl.FAIL_NONE)
}

/** The failure the delete-everything answer shows: the server first, then the phone and the model. */
internal fun everythingFailureOf(deleted: EverythingDeleted): Int {
    val training: DeleteResult? = deleted.training
    return when {
        training is DeleteResult.ServerDeletePending -> TrainingControl.FAIL_DELETE_PENDING
        training is DeleteResult.LocalFailed -> TrainingControl.FAIL_THIS_PHONE
        deleted.model == UserModelRemoval.BUSY -> TrainingControl.FAIL_NOT_TURNED_ON
        deleted.model == UserModelRemoval.FAILED -> TrainingControl.FAIL_THIS_PHONE
        else -> TrainingControl.FAIL_NONE
    }
}

/** The failure a download answer shows: a refused or too large model is the model-refused line, the rest as any other failure. */
internal fun downloadFailureConstant(failure: TrainingFailure): Int =
    if (failure == TrainingFailure.TOO_LARGE || failure == TrainingFailure.REFUSED) TrainingControl.FAIL_MODEL_REFUSED else trainingFailureConstant(failure)

/** The failure an upload answer shows: a refused or too large upload is the upload-refused line, the rest as any other failure. */
internal fun uploadFailureConstant(failure: TrainingFailure): Int =
    if (failure == TrainingFailure.REFUSED || failure == TrainingFailure.TOO_LARGE) TrainingControl.FAIL_UPLOAD_REFUSED else trainingFailureConstant(failure)

/** The failure constant for one training failure. */
internal fun trainingFailureConstant(failure: TrainingFailure): Int = when (failure) {
    TrainingFailure.NOT_SIGNED_IN -> TrainingControl.FAIL_NOT_SIGNED_IN
    TrainingFailure.NO_SERVER -> TrainingControl.FAIL_NO_SERVER
    TrainingFailure.REFUSED -> TrainingControl.FAIL_MODEL_REFUSED
    TrainingFailure.TOO_LARGE -> TrainingControl.FAIL_THIS_PHONE
    TrainingFailure.NETWORK, TrainingFailure.UNAVAILABLE -> TrainingControl.FAIL_TRY_LATER
}

/**
 * Whether the configured server address is plain http. An empty or unparseable address is not plain http, and
 * neither is any other scheme. Only the scheme and the host are read.
 */
internal fun isPlainHttpAddress(address: String): Boolean {
    val text: String = address.trim()
    if (text.isEmpty()) return false
    return try {
        val uri = URI(text)
        uri.scheme?.equals("http", ignoreCase = true) == true && !uri.host.isNullOrBlank()
    } catch (e: URISyntaxException) {
        false
    }
}
