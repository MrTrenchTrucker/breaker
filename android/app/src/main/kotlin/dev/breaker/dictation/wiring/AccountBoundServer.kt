package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer

/**
 * The server port of one session, bound to the account the session was built for. All six server calls first check that
 * this account is still the signed-in one, and answer [TrainingResult.NotSignedIn] without calling [inner] when it is
 * not, so an account change between two calls of one session never sends the old account's samples or deletes under
 * the new account. The window between that check and the send inside [inner] remains.
 * If the account changes while a delete is owed, nothing is sent under the new account. The owed mark survives only
 * when it was written after the change cleared the training folder; a mark written before the change is lost with
 * that folder, and the server keeps those samples until that account deletes again.
 */
internal class AccountBoundServer(
    private val inner: TrainingServer,
    private val boundAccount: Long,
    private val currentAccount: () -> Long?,
) : TrainingServer {
    private fun bound(): Boolean = currentAccount() == boundAccount

    override fun uploadSample(kind: PhraseKind, sampleId: String, wav: ByteArray): TrainingResult<Unit> =
        if (bound()) inner.uploadSample(kind, sampleId, wav) else TrainingResult.NotSignedIn

    override fun startJob(): TrainingResult<JobId> = if (bound()) inner.startJob() else TrainingResult.NotSignedIn

    override fun jobStatus(job: JobId): TrainingResult<JobStatus> = if (bound()) inner.jobStatus(job) else TrainingResult.NotSignedIn

    override fun downloadModel(job: JobId, kind: PhraseKind): TrainingResult<ModelReply> =
        if (bound()) inner.downloadModel(job, kind) else TrainingResult.NotSignedIn

    override fun deleteMySamples(): TrainingResult<Unit> = if (bound()) inner.deleteMySamples() else TrainingResult.NotSignedIn

    override fun deleteMyModel(): TrainingResult<Unit> = if (bound()) inner.deleteMyModel() else TrainingResult.NotSignedIn
}
