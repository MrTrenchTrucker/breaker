package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingLimits
import dev.breaker.dictation.training.client.TrainingResult
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the training server makes of a reply: the job and the status it reads, the token it never keeps, and the model
 * download with its three headers, its cap and its closing. Typed fakes only; not tried on a phone or against a live
 * trainer.
 */
class HttpTrainingServerReplyTest {

    private val transport = ScriptedTrainingTransport()
    private var session: AddressedSession? = trainingSession()
    private val job = JobId("job-1")
    private val sha = "ab".repeat(32)
    private val goodHeaders: List<Pair<String, String>> = listOf(
        "X-Model-Sha256" to sha,
        "X-Model-Size-Bytes" to "3",
        "X-Model-Samples-Used" to "15",
    )

    private fun server(cap: Long = TrainingLimits.MAX_MODEL_BYTES): HttpTrainingServer =
        HttpTrainingServer(transport, { session }, { true }, cap)

    private fun reply(status: Int, body: String) {
        transport.reply = BytesReply(status, body.toByteArray(Charsets.UTF_8))
    }

    private fun statusOf(body: String): TrainingResult<JobStatus> {
        reply(200, body)
        return server().jobStatus(job)
    }

    private fun download(
        headers: List<Pair<String, String>> = goodHeaders,
        bytes: ByteArray = byteArrayOf(1, 2, 3),
        status: Int = 200,
        cap: Long = TrainingLimits.MAX_MODEL_BYTES,
        body: TrackedBody = TrackedBody(bytes),
    ): Pair<TrainingResult<ModelReply>, TrackedBody> {
        transport.stream = trainingStream(status, headers, body)
        return server(cap).downloadModel(job, PhraseKind.WAKE) to body
    }

    @Test
    fun `a status reads the state and the failure of the job`() {
        assertEquals("app: queued", TrainingResult.Ok(JobStatus.Queued), statusOf("{\"job_id\":\"job-1\",\"state\":\"queued\"}"))
        assertEquals("app: running", TrainingResult.Ok(JobStatus.Running), statusOf("{\"job_id\":\"job-1\",\"state\":\"running\"}"))
        assertEquals("app: done", TrainingResult.Ok(JobStatus.Done), statusOf("{\"job_id\":\"job-1\",\"state\":\"done\"}"))
        assertEquals(
            "app: failed with too few samples",
            TrainingResult.Ok(JobStatus.Failed(JobFailure.TOO_FEW_SAMPLES)),
            statusOf("{\"job_id\":\"job-1\",\"state\":\"failed\",\"failure\":\"too_few_samples\"}"),
        )
        assertEquals(
            "app: failed with a training error",
            TrainingResult.Ok(JobStatus.Failed(JobFailure.TRAINING_ERROR)),
            statusOf("{\"job_id\":\"job-1\",\"state\":\"failed\",\"failure\":\"training_error\"}"),
        )
    }

    @Test
    fun `a status reply that is not the status of this job is unavailable`() {
        val bad = listOf(
            "",
            "not json",
            "{\"job_id\":\"job-1\"}",
            "{\"job_id\":\"job-1\",\"state\":\"weird\"}",
            "{\"job_id\":\"job-2\",\"state\":\"done\"}",
            "{\"job_id\":\"job-1\",\"state\":\"failed\"}",
            "{\"job_id\":\"job-1\",\"state\":\"failed\",\"failure\":\"other\"}",
            "{\"job_id\":\"job-1\",\"state\":\"done\",\"failure\":\"training_error\"}",
        )
        for (body in bad) {
            assertEquals("app: the status reply '$body' was not unavailable", TrainingResult.Unavailable, statusOf(body))
        }
    }

    @Test
    fun `a start reply with no usable job is unavailable`() {
        for (body in listOf("", "{}", "{\"job_id\":\"a/b\",\"state\":\"queued\"}", "{\"job_id\":\"job-1\",\"state\":\"weird\"}")) {
            reply(202, body)
            assertEquals("app: the start reply '$body' was not unavailable", TrainingResult.Unavailable, server().startJob())
        }
    }

    @Test
    fun `the token and the address are read for each call and no object keeps them`() {
        reply(204, "")
        server().deleteMyModel()
        session = trainingSession(base = "https://other.example", token = "token-two")
        server().deleteMyModel()
        assertEquals("app: the first call used another token", "Bearer token-one", transport.sent[0].headers.single().second)
        assertEquals("app: the second call kept the first token", "Bearer token-two", transport.sent[1].headers.single().second)
        assertEquals("app: the second call kept the first address", "https://other.example/v1/training/model", transport.sent[1].url)
        val text = server().toString()
        assertFalse("app: the server text names a token", text.contains("token"))
        assertEquals("app: the server text is not fixed", "HttpTrainingServer", text)
    }

    @Test
    fun `a model download is a get with the kind query under the model cap`() {
        download()
        val request = transport.sent.single()
        assertEquals("app: the download is not a GET", CallMethod.GET, request.method)
        assertEquals("app: the download path is wrong", "https://server.example/v1/training/jobs/job-1/model?kind=wake", request.url)
        assertEquals("app: the download headers are wrong", listOf("Authorization" to "Bearer token-one"), request.headers)
        assertEquals("app: the download reply cap is not the model cap", TrainingLimits.MAX_MODEL_BYTES, request.limits.maxReplyBytes)
        transport.stream = trainingStream(200, goodHeaders, TrackedBody(byteArrayOf(1)))
        server().downloadModel(job, PhraseKind.SEND)
        assertTrue("app: the send kind is not in the query", transport.sent[1].url.endsWith("/model?kind=send"))
    }

    @Test
    fun `a model reply carries the declared digest, size and count and the bytes read, and the body is closed`() {
        val (result, body) = download(headers = goodHeaders.map { it.first.lowercase() to it.second })
        val value = (result as? TrainingResult.Ok<*>)?.value as ModelReply
        assertEquals("app: the declared digest changed", sha, value.sha256)
        assertEquals("app: the declared size changed", 3L, value.sizeBytes)
        assertEquals("app: the declared count changed", 15, value.samplesUsed)
        assertArrayEquals("app: the model bytes changed", byteArrayOf(1, 2, 3), value.bytes)
        assertTrue("app: the body was not closed", body.closed)
    }

    @Test
    fun `the size the server declares is passed on as declared and the client checks it`() {
        val headers = listOf("X-Model-Sha256" to sha, "X-Model-Size-Bytes" to "9", "X-Model-Samples-Used" to "15")
        val (result, _) = download(headers = headers)
        val value = (result as? TrainingResult.Ok<*>)?.value as ModelReply
        assertEquals("app: the declared size was replaced by the byte count", 9L, value.sizeBytes)
        assertEquals("app: the bytes read changed", 3, value.bytes.size)
    }

    @Test
    fun `a download that is not 200 answers by the contract and closes the body`() {
        val expected = mapOf(401 to TrainingResult.NotSignedIn, 404 to TrainingResult.Refused, 409 to TrainingResult.Refused, 503 to TrainingResult.Unavailable)
        for ((status, answer) in expected) {
            val (result, body) = download(status = status)
            assertEquals("app: the download status $status answered wrong", answer, result)
            assertTrue("app: the body of status $status was not closed", body.closed)
        }
    }

    @Test
    fun `a model reply with a missing, repeated or unreadable header is unavailable`() {
        val broken = listOf(
            goodHeaders.drop(1),
            goodHeaders.filter { it.first != "X-Model-Size-Bytes" },
            goodHeaders.dropLast(1),
            goodHeaders + ("x-model-sha256" to sha),
            goodHeaders.map { if (it.first == "X-Model-Size-Bytes") it.first to "abc" else it },
            goodHeaders.map { if (it.first == "X-Model-Samples-Used") it.first to "-1" else it },
        )
        for (headers in broken) {
            val (result, body) = download(headers = headers)
            assertEquals("app: a reply with the headers $headers was not unavailable", TrainingResult.Unavailable, result)
            assertTrue("app: the body was not closed", body.closed)
        }
    }

    @Test
    fun `a body over the cap is too large and exactly the cap is read`() {
        val (over, body) = download(bytes = ByteArray(5), cap = 4L)
        assertEquals("app: a body over the cap was not TooLarge", TrainingResult.TooLarge, over)
        assertTrue("app: the body over the cap was not closed", body.closed)
        val (exact, _) = download(bytes = ByteArray(4), cap = 4L)
        assertTrue("app: a body of exactly the cap was refused", exact is TrainingResult.Ok<*>)
    }

    @Test
    fun `a body that fails while it is read answers Network and is closed`() {
        val (result, body) = download(body = TrackedBody(byteArrayOf(1, 2, 3), IOException("cut")))
        assertEquals("app: a failed read was not Network", TrainingResult.Network, result)
        assertTrue("app: the failed body was not closed", body.closed)
    }

    @Test
    fun `a transport refusal on the open call answers by its reason and a bad job id is refused unsent`() {
        transport.failure = HttpRefusal(HttpRefusalReason.REPLY_TOO_LARGE)
        assertEquals("app: a refused reply size was not TooLarge", TrainingResult.TooLarge, server().downloadModel(job, PhraseKind.WAKE))
        transport.failure = null
        val before = transport.sent.size
        assertEquals("app: a bad job id was not refused", TrainingResult.Refused, server().downloadModel(JobId("a/b"), PhraseKind.WAKE))
        session = null
        assertEquals("app: no session was not NotSignedIn", TrainingResult.NotSignedIn, server().downloadModel(job, PhraseKind.WAKE))
        assertEquals("app: a download that was refused locally was sent", before, transport.sent.size)
    }
}
