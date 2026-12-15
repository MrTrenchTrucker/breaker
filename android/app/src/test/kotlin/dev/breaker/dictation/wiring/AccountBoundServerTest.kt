package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingResult
import dev.breaker.dictation.training.client.TrainingServer
import org.junit.Assert.assertEquals
import org.junit.Test

/** A server that records each call by name and answers the answer it is given for that call. Not a test class. */
internal class CountingTrainingServer : TrainingServer {
    val calls: MutableList<String> = ArrayList()
    var upload: TrainingResult<Unit> = TrainingResult.Ok(Unit)
    var start: TrainingResult<JobId> = TrainingResult.Ok(JobId("job-1"))
    var status: TrainingResult<JobStatus> = TrainingResult.Ok(JobStatus.Running)
    var download: TrainingResult<ModelReply> = TrainingResult.Ok(fakeModelReply())
    var deleteSamples: TrainingResult<Unit> = TrainingResult.Ok(Unit)
    var deleteModel: TrainingResult<Unit> = TrainingResult.Ok(Unit)

    override fun uploadSample(kind: PhraseKind, sampleId: String, wav: ByteArray): TrainingResult<Unit> {
        calls.add("upload")
        return upload
    }

    override fun startJob(): TrainingResult<JobId> {
        calls.add("start")
        return start
    }

    override fun jobStatus(job: JobId): TrainingResult<JobStatus> {
        calls.add("status")
        return status
    }

    override fun downloadModel(job: JobId, kind: PhraseKind): TrainingResult<ModelReply> {
        calls.add("download")
        return download
    }

    override fun deleteMySamples(): TrainingResult<Unit> {
        calls.add("delete samples")
        return deleteSamples
    }

    override fun deleteMyModel(): TrainingResult<Unit> {
        calls.add("delete model")
        return deleteModel
    }
}

/**
 * The server port of a session is bound to the account the session was built for. For each of the six calls: with the
 * bound account the inner server is called once and its answer comes back; after the account changed the call answers
 * NotSignedIn and the inner server sees no call; and a second call after a switch answers NotSignedIn while the inner
 * server still has the one call of before.
 */
class AccountBoundServerTest {

    private var current: Long? = BOUND
    private val inner = CountingTrainingServer()
    private val server = AccountBoundServer(inner, BOUND) { current }

    companion object {
        private const val BOUND: Long = 7L
    }

    @Test
    fun `an upload with the bound account is delegated once and answers the inner answer`() {
        assertEquals("app: the bound upload did not answer the inner answer", TrainingResult.Ok(Unit), server.uploadSample(PhraseKind.WAKE, "s1", ByteArray(2)))
        assertEquals("app: the bound upload was not delegated once", listOf("upload"), inner.calls)
        current = 8L
        assertEquals("app: an upload after the account switch was not refused", TrainingResult.NotSignedIn, server.uploadSample(PhraseKind.WAKE, "s2", ByteArray(2)))
        assertEquals("app: an upload after the account switch reached the inner server", listOf("upload"), inner.calls)
    }

    @Test
    fun `an upload after the account changed is refused and the inner server sees no call`() {
        current = 8L
        assertEquals("app: an upload under another account was not refused", TrainingResult.NotSignedIn, server.uploadSample(PhraseKind.WAKE, "s1", ByteArray(2)))
        assertEquals("app: an upload under another account reached the inner server", emptyList<String>(), inner.calls)
    }

    @Test
    fun `a job start with the bound account is delegated once and answers the inner answer`() {
        assertEquals("app: the bound start did not answer the inner answer", TrainingResult.Ok(JobId("job-1")), server.startJob())
        assertEquals("app: the bound start was not delegated once", listOf("start"), inner.calls)
        current = 8L
        assertEquals("app: a start after the account switch was not refused", TrainingResult.NotSignedIn, server.startJob())
        assertEquals("app: a start after the account switch reached the inner server", listOf("start"), inner.calls)
    }

    @Test
    fun `a job start after the account changed is refused and the inner server sees no call`() {
        current = 8L
        assertEquals("app: a start under another account was not refused", TrainingResult.NotSignedIn, server.startJob())
        assertEquals("app: a start under another account reached the inner server", emptyList<String>(), inner.calls)
    }

    @Test
    fun `a job status with the bound account is delegated once and answers the inner answer`() {
        assertEquals("app: the bound status did not answer the inner answer", TrainingResult.Ok(JobStatus.Running), server.jobStatus(JobId("job-1")))
        assertEquals("app: the bound status was not delegated once", listOf("status"), inner.calls)
        current = 8L
        assertEquals("app: a status after the account switch was not refused", TrainingResult.NotSignedIn, server.jobStatus(JobId("job-1")))
        assertEquals("app: a status after the account switch reached the inner server", listOf("status"), inner.calls)
    }

    @Test
    fun `a job status after the account changed is refused and the inner server sees no call`() {
        current = 8L
        assertEquals("app: a status under another account was not refused", TrainingResult.NotSignedIn, server.jobStatus(JobId("job-1")))
        assertEquals("app: a status under another account reached the inner server", emptyList<String>(), inner.calls)
    }

    @Test
    fun `a model download with the bound account is delegated once and answers the inner answer`() {
        assertEquals("app: the bound download did not answer the inner answer", inner.download, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
        assertEquals("app: the bound download was not delegated once", listOf("download"), inner.calls)
        current = 8L
        assertEquals("app: a download after the account switch was not refused", TrainingResult.NotSignedIn, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
        assertEquals("app: a download after the account switch reached the inner server", listOf("download"), inner.calls)
    }

    @Test
    fun `a model download after the account changed is refused and the inner server sees no call`() {
        current = 8L
        assertEquals("app: a download under another account was not refused", TrainingResult.NotSignedIn, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
        assertEquals("app: a download under another account reached the inner server", emptyList<String>(), inner.calls)
    }

    @Test
    fun `a samples delete with the bound account is delegated once and answers the inner answer`() {
        assertEquals("app: the bound samples delete did not answer the inner answer", TrainingResult.Ok(Unit), server.deleteMySamples())
        assertEquals("app: the bound samples delete was not delegated once", listOf("delete samples"), inner.calls)
        current = 8L
        assertEquals("app: a samples delete after the account switch was not refused", TrainingResult.NotSignedIn, server.deleteMySamples())
        assertEquals("app: a samples delete after the account switch reached the inner server", listOf("delete samples"), inner.calls)
    }

    @Test
    fun `a samples delete after the account changed is refused and the inner server sees no call`() {
        current = 8L
        assertEquals("app: a samples delete under another account was not refused", TrainingResult.NotSignedIn, server.deleteMySamples())
        assertEquals("app: a samples delete under another account reached the inner server", emptyList<String>(), inner.calls)
    }

    @Test
    fun `a model delete with the bound account is delegated once and answers the inner answer`() {
        assertEquals("app: the bound model delete did not answer the inner answer", TrainingResult.Ok(Unit), server.deleteMyModel())
        assertEquals("app: the bound model delete was not delegated once", listOf("delete model"), inner.calls)
        current = 8L
        assertEquals("app: a model delete after the account switch was not refused", TrainingResult.NotSignedIn, server.deleteMyModel())
        assertEquals("app: a model delete after the account switch reached the inner server", listOf("delete model"), inner.calls)
    }

    @Test
    fun `a model delete after the account changed is refused and the inner server sees no call`() {
        current = 8L
        assertEquals("app: a model delete under another account was not refused", TrainingResult.NotSignedIn, server.deleteMyModel())
        assertEquals("app: a model delete under another account reached the inner server", emptyList<String>(), inner.calls)
    }
}
