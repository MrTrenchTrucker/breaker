package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingLimits
import dev.breaker.dictation.training.client.TrainingResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The training server over a scripted transport: what each of the six calls sends, how every status answers (the
 * contract names the answer of each), when nothing is sent, and how a transport failure answers. Typed fakes only;
 * not tried on a phone or against a live trainer.
 */
class HttpTrainingServerTest {

    private val transport = ScriptedTrainingTransport()
    private var session: AddressedSession? = trainingSession()
    private var configured: Boolean = true
    private val wav = ByteArray(100) { 1 }
    private val job = JobId("job-1")

    private fun server(): HttpTrainingServer = HttpTrainingServer(transport, { session }, { configured })

    private fun reply(status: Int, body: String = "") {
        transport.reply = BytesReply(status, body.toByteArray(Charsets.UTF_8))
    }

    private val jobBody = "{\"job_id\":\"job-1\",\"state\":\"queued\"}"
    private val statusBody = "{\"job_id\":\"job-1\",\"state\":\"running\"}"

    private val failureOf: Map<Int, TrainingResult<Nothing>> = mapOf(
        401 to TrainingResult.NotSignedIn,
        400 to TrainingResult.Refused,
        403 to TrainingResult.Refused,
        404 to TrainingResult.Refused,
        409 to TrainingResult.Refused,
        413 to TrainingResult.TooLarge,
        429 to TrainingResult.Unavailable,
        503 to TrainingResult.Unavailable,
        500 to TrainingResult.Unavailable,
        302 to TrainingResult.Unavailable,
    )

    /** Every status that is not the call's success answers as the contract says, through the call [call] named [name]. */
    private fun assertTable(name: String, call: () -> TrainingResult<*>) {
        for ((status, expected) in failureOf) {
            reply(status)
            assertEquals("app: $name did not answer $expected for status $status", expected, call())
        }
    }

    @Test
    fun `an upload is a put of the bytes to the kind and sample path with the bearer`() {
        reply(200, TrainingReceiptExample.of("wake", "sample-1", wav.size))
        assertEquals("app: an upload with 200 was not Ok", TrainingResult.Ok(Unit), server().uploadSample(PhraseKind.WAKE, "sample-1", wav))
        val request = transport.sent.single()
        assertEquals("app: the upload is not a PUT", CallMethod.PUT, request.method)
        assertEquals("app: the upload path is wrong", "https://server.example/v1/training/samples/wake/sample-1", request.url)
        assertEquals(
            "app: the upload headers are wrong",
            listOf("Authorization" to "Bearer token-one", "Content-Type" to "application/octet-stream"),
            request.headers,
        )
        assertSame("app: the upload body is not the sample", wav, request.body)
    }

    @Test
    fun `the send kind goes in the path as send`() {
        reply(200)
        server().uploadSample(PhraseKind.SEND, "sample-2", wav)
        assertTrue("app: the send kind is not in the path", transport.sent.single().url.endsWith("/v1/training/samples/send/sample-2"))
    }

    @Test
    fun `an upload answers every status as the contract says and only 200 is Ok`() {
        assertTable("upload") { server().uploadSample(PhraseKind.WAKE, "sample-1", wav) }
        for (status in listOf(202, 204)) {
            reply(status)
            assertEquals("app: an upload with $status was Ok", TrainingResult.Unavailable, server().uploadSample(PhraseKind.WAKE, "sample-1", wav))
        }
    }

    @Test
    fun `a start is a post with an empty body and answers the job of 200 and of 202`() {
        for (status in listOf(200, 202)) {
            reply(status, jobBody)
            assertEquals("app: a start with $status was not the job", TrainingResult.Ok(job), server().startJob())
        }
        val request = transport.sent.first()
        assertEquals("app: the start is not a POST", CallMethod.POST, request.method)
        assertEquals("app: the start path is wrong", "https://server.example/v1/training/jobs", request.url)
        assertEquals("app: the start has a body that is not empty", 0, request.body!!.size)
        assertEquals("app: the start headers are wrong", listOf("Authorization" to "Bearer token-one"), request.headers)
    }

    @Test
    fun `a start answers every failure status as the contract says`() {
        assertTable("start") { server().startJob() }
    }

    @Test
    fun `a status is a get of the job path and answers every failure status as the contract says`() {
        reply(200, statusBody)
        assertEquals("app: a running status was not Running", TrainingResult.Ok(JobStatus.Running), server().jobStatus(job))
        val request = transport.sent.single()
        assertEquals("app: the status is not a GET", CallMethod.GET, request.method)
        assertEquals("app: the status path is wrong", "https://server.example/v1/training/jobs/job-1", request.url)
        assertTable("status") { server().jobStatus(job) }
    }

    @Test
    fun `the two deletes are deletes that answer 204 as Ok and nothing else as Ok`() {
        reply(204)
        assertEquals("app: the samples delete with 204 was not Ok", TrainingResult.Ok(Unit), server().deleteMySamples())
        assertEquals("app: the model delete with 204 was not Ok", TrainingResult.Ok(Unit), server().deleteMyModel())
        assertEquals("app: the samples delete path is wrong", "https://server.example/v1/training/samples", transport.sent[0].url)
        assertEquals("app: the model delete path is wrong", "https://server.example/v1/training/model", transport.sent[1].url)
        assertTrue("app: a delete is not a DELETE", transport.sent.all { it.method == CallMethod.DELETE && it.body == null })
        assertTable("samples delete") { server().deleteMySamples() }
        assertTable("model delete") { server().deleteMyModel() }
        reply(200)
        assertEquals("app: a delete with 200 was Ok", TrainingResult.Unavailable, server().deleteMyModel())
    }

    @Test
    fun `with no session nothing is sent and the answer is not signed in or no server`() {
        session = null
        assertEquals("app: no session with a server was not NotSignedIn", TrainingResult.NotSignedIn, server().startJob())
        configured = false
        assertEquals("app: no session and no server was not NoServer", TrainingResult.NoServer, server().deleteMyModel())
        assertEquals("app: no session and no server was not NoServer for a status", TrainingResult.NoServer, server().jobStatus(job))
        assertTrue("app: a call with no session was sent", transport.sent.isEmpty())
    }

    @Test
    fun `a session with a blank address is no server and sends nothing`() {
        session = trainingSession(base = "  ")
        assertEquals("app: a blank address was not NoServer", TrainingResult.NoServer, server().startJob())
        assertTrue("app: a call with a blank address was sent", transport.sent.isEmpty())
    }

    @Test
    fun `an id that breaks the contract pattern, an empty sample and a sample over the cap are answered before sending`() {
        for (bad in listOf("", "a/b", "a b", "x".repeat(65), "..")) {
            assertEquals("app: the sample id '$bad' was not refused", TrainingResult.Refused, server().uploadSample(PhraseKind.WAKE, bad, wav))
        }
        assertEquals("app: an empty sample was not refused", TrainingResult.Refused, server().uploadSample(PhraseKind.WAKE, "sample-1", ByteArray(0)))
        val over = ByteArray(TrainingLimits.MAX_UPLOAD_BYTES + 1)
        assertEquals("app: a sample over the cap was not TooLarge", TrainingResult.TooLarge, server().uploadSample(PhraseKind.WAKE, "sample-1", over))
        assertEquals("app: a job id with a slash was not refused", TrainingResult.Refused, server().jobStatus(JobId("a/b")))
        assertTrue("app: a refused call was sent", transport.sent.isEmpty())
    }

    @Test
    fun `a sample of exactly the cap is sent`() {
        reply(200, TrainingReceiptExample.of("wake", "sample-1", TrainingLimits.MAX_UPLOAD_BYTES))
        val exact = ByteArray(TrainingLimits.MAX_UPLOAD_BYTES)
        assertEquals("app: a sample of the cap was not Ok", TrainingResult.Ok(Unit), server().uploadSample(PhraseKind.WAKE, "sample-1", exact))
    }

    @Test
    fun `a lost connection answers Network`() {
        transport.failure = IOException("lost")
        assertEquals("app: a lost connection was not Network", TrainingResult.Network, server().startJob())
    }

    @Test
    fun `a refusal of the transport answers by its reason`() {
        val expected = mapOf(
            HttpRefusalReason.NOT_HTTPS to TrainingResult.Refused,
            HttpRefusalReason.BAD_HEADER to TrainingResult.Refused,
            HttpRefusalReason.REPLY_TOO_LARGE to TrainingResult.TooLarge,
            HttpRefusalReason.LENGTH_MISMATCH to TrainingResult.Network,
        )
        for ((reason, answer) in expected) {
            transport.failure = HttpRefusal(reason)
            assertEquals("app: the refusal $reason answered wrong", answer, server().startJob())
        }
    }
}
