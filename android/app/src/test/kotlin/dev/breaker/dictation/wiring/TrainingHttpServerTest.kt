package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.training.client.JobFailure
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.JobStatus
import dev.breaker.dictation.training.client.TrainingResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The six training calls over the transport: requests, status mapping, local refusals, no session. */
class TrainingHttpServerTest {

    private val fake = TrainingFakeTransport()
    private var configured = TRAINING_BASE
    private var session = trainingSession()
    private var signedIn = true
    private val server = TrainingHttpServer(fake, { configured }, { if (signedIn) session else null })
    private val wav = ByteArray(100) { 1 }

    @Test
    fun `no session with no configured address is NoServer and nothing is sent`() {
        signedIn = false
        configured = " "
        assertEquals(TrainingResult.NoServer, server.uploadSample(PhraseKind.WAKE, "s1", wav))
        assertEquals(TrainingResult.NoServer, server.startJob())
        assertEquals(TrainingResult.NoServer, server.downloadModel(JobId("j1"), PhraseKind.WAKE))
        assertTrue("no request may be sent without a session", fake.requests.isEmpty())
    }

    @Test
    fun `no session with a configured address is NotSignedIn and nothing is sent`() {
        signedIn = false
        assertEquals(TrainingResult.NotSignedIn, server.deleteMySamples())
        assertEquals(TrainingResult.NotSignedIn, server.jobStatus(JobId("j1")))
        assertEquals(TrainingResult.NotSignedIn, server.downloadModel(JobId("j1"), PhraseKind.SEND))
        assertTrue("no request may be sent without a session", fake.requests.isEmpty())
    }

    @Test
    fun `a session with a blank address counts as no session`() {
        session = trainingSession(base = "")
        assertEquals(TrainingResult.NotSignedIn, server.deleteMyModel())
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `an upload is a PUT of the WAV to the kind and id path with the bearer token`() {
        fake.reply(200, """{"sample_id":"s1","kind":"send","size_bytes":100,"count":1}""")
        assertEquals(TrainingResult.Ok(Unit), server.uploadSample(PhraseKind.SEND, "s-1_A", wav))
        val call = fake.requests.single()
        assertEquals(CallMethod.PUT, call.method)
        assertEquals("$TRAINING_BASE/v1/training/samples/send/s-1_A", call.url)
        assertEquals(listOf("Authorization" to "Bearer $TRAINING_TOKEN", "Content-Type" to "application/octet-stream"), call.headers)
        assertArrayEquals(wav, call.body)
    }

    @Test
    fun `an upload the contract would refuse is refused before any call`() {
        assertEquals(TrainingResult.Refused, server.uploadSample(PhraseKind.WAKE, "../x", wav))
        assertEquals(TrainingResult.Refused, server.uploadSample(PhraseKind.WAKE, "a".repeat(65), wav))
        assertEquals(TrainingResult.Refused, server.uploadSample(PhraseKind.WAKE, "s1", ByteArray(0)))
        assertEquals(TrainingResult.TooLarge, server.uploadSample(PhraseKind.WAKE, "s1", ByteArray(131_073)))
        assertTrue("a refused upload must not reach the transport", fake.requests.isEmpty())
    }

    @Test
    fun `an upload of exactly 128 KiB is sent`() {
        fake.reply(200)
        assertEquals(TrainingResult.Ok(Unit), server.uploadSample(PhraseKind.WAKE, "s1", ByteArray(131_072)))
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `each status of the contract maps to its typed answer`() {
        val table = listOf(
            401 to TrainingResult.NotSignedIn, 400 to TrainingResult.Refused, 403 to TrainingResult.Refused,
            404 to TrainingResult.Refused, 409 to TrainingResult.Refused, 413 to TrainingResult.TooLarge,
            429 to TrainingResult.Unavailable, 503 to TrainingResult.Unavailable, 500 to TrainingResult.Unavailable,
            502 to TrainingResult.Unavailable, 302 to TrainingResult.Refused, 201 to TrainingResult.Refused,
        )
        for ((status, expected) in table) {
            fake.reply(status, """{"error":"x","message":"y"}""")
            assertEquals("upload answered $status", expected, server.uploadSample(PhraseKind.WAKE, "s1", wav))
            fake.reply(status)
            assertEquals("delete answered $status", expected, server.deleteMySamples())
        }
    }

    @Test
    fun `a connection problem is Network and a refusal of the http module is Refused`() {
        fake.failSend(IOException("down"))
        assertEquals(TrainingResult.Network, server.startJob())
        fake.failSend(HttpRefusal(HttpRefusalReason.BAD_HEADER))
        assertEquals(TrainingResult.Refused, server.startJob())
        fake.failSend(HttpRefusal(HttpRefusalReason.REPLY_TOO_LARGE))
        assertEquals(TrainingResult.TooLarge, server.startJob())
    }

    @Test
    fun `the deletes are DELETE calls with no body and only 204 is Ok`() {
        fake.reply(204)
        fake.reply(204)
        assertEquals(TrainingResult.Ok(Unit), server.deleteMySamples())
        assertEquals(TrainingResult.Ok(Unit), server.deleteMyModel())
        assertEquals(listOf("$TRAINING_BASE/v1/training/samples", "$TRAINING_BASE/v1/training/model"), fake.requests.map { it.url })
        assertTrue(fake.requests.all { it.method == CallMethod.DELETE && it.body == null })
        assertEquals(listOf("Authorization" to "Bearer $TRAINING_TOKEN"), fake.requests[0].headers)
        fake.reply(200)
        assertEquals(TrainingResult.Refused, server.deleteMyModel())
    }

    @Test
    fun `a start is a POST with no body and reads the job of a 200 or a 202`() {
        fake.reply(202, """{"job_id":"job-7f3a9c21","state":"queued"}""")
        fake.reply(200, """{"state":"running","job_id":"job-1","extra":[1,{"a":null}]}""")
        assertEquals(TrainingResult.Ok(JobId("job-7f3a9c21")), server.startJob())
        assertEquals(TrainingResult.Ok(JobId("job-1")), server.startJob())
        assertEquals("$TRAINING_BASE/v1/training/jobs", fake.requests[0].url)
        assertEquals(CallMethod.POST, fake.requests[0].method)
        assertNull(fake.requests[0].body)
    }

    @Test
    fun `a start answer that is not a valid job is Refused`() {
        for (body in listOf("", "{}", """{"job_id":"j1"}""", """{"job_id":"j 1","state":"queued"}""", """{"job_id":"j1","state":"QUEUED"}""", "[]", """{"job_id":"j1","state":"queued"} x""")) {
            fake.reply(202, body)
            assertEquals("body <$body>", TrainingResult.Refused, server.startJob())
        }
    }

    @Test
    fun `a status call reads each state of the job it asked for`() {
        fake.reply(200, """{"job_id":"j1","state":"queued"}""")
        fake.reply(200, """{"job_id":"j1","state":"running","failure":null}""")
        fake.reply(200, """{"job_id":"j1","state":"done"}""")
        fake.reply(200, """{"job_id":"j1","state":"failed","failure":"too_few_samples"}""")
        fake.reply(200, """{"job_id":"j1","state":"failed","failure":"training_error"}""")
        val job = JobId("j1")
        assertEquals(TrainingResult.Ok(JobStatus.Queued), server.jobStatus(job))
        assertEquals(TrainingResult.Ok(JobStatus.Running), server.jobStatus(job))
        assertEquals(TrainingResult.Ok(JobStatus.Done), server.jobStatus(job))
        assertEquals(TrainingResult.Ok(JobStatus.Failed(JobFailure.TOO_FEW_SAMPLES)), server.jobStatus(job))
        assertEquals(TrainingResult.Ok(JobStatus.Failed(JobFailure.TRAINING_ERROR)), server.jobStatus(job))
        assertEquals("$TRAINING_BASE/v1/training/jobs/j1", fake.requests[0].url)
        assertEquals(CallMethod.GET, fake.requests[0].method)
    }

    @Test
    fun `a status answer for another job or with a failure that does not fit is Refused`() {
        for (body in listOf(
            """{"job_id":"j2","state":"done"}""",
            """{"job_id":"j1","state":"failed"}""",
            """{"job_id":"j1","state":"done","failure":"training_error"}""",
            """{"job_id":"j1","state":"failed","failure":"oops"}""",
            """{"job_id":"j1","job_id":"j1","state":"done"}""",
        )) {
            fake.reply(200, body)
            assertEquals("body <$body>", TrainingResult.Refused, server.jobStatus(JobId("j1")))
        }
    }

    @Test
    fun `a job id the contract would refuse is refused before any call`() {
        assertEquals(TrainingResult.Refused, server.jobStatus(JobId("../admin")))
        assertEquals(TrainingResult.Refused, server.downloadModel(JobId("a/b"), PhraseKind.WAKE))
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `the token never shows in a string form`() {
        assertFalse(server.toString().contains(TRAINING_TOKEN))
        fake.reply(204)
        server.deleteMySamples()
        assertFalse(fake.requests.single().toString().contains(TRAINING_TOKEN))
    }
}
