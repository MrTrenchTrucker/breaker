package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.ModelReply
import dev.breaker.dictation.training.client.TrainingResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** The model download: one open call, the three contract headers, the body, and the reply always closed. */
class TrainingHttpServerModelTest {

    private val fake = TrainingFakeTransport()
    private val server = TrainingHttpServer(fake, { TRAINING_BASE }, { trainingSession() })
    private val bytes = ByteArray(300) { (it % 7).toByte() }
    private val sha = "ab".repeat(32)

    private fun headers(
        sha256: String? = sha,
        size: String? = "300",
        used: String? = "20",
    ): List<Pair<String, String>> = listOfNotNull(
        sha256?.let { "X-Model-Sha256" to it },
        size?.let { "x-model-size-bytes" to it },
        used?.let { "X-MODEL-SAMPLES-USED" to it },
        "Content-Length" to "300",
    )

    private fun ok(result: TrainingResult<ModelReply>): ModelReply = when (result) {
        is TrainingResult.Ok -> result.value
        else -> {
            fail("expected a model, got $result")
            throw AssertionError()
        }
    }

    @Test
    fun `a download opens the model path of the job with the kind and reads the headers and the bytes`() {
        fake.stream(200, bytes, headers())
        val reply = ok(server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
        assertEquals(sha, reply.sha256)
        assertEquals(300L, reply.sizeBytes)
        assertEquals(20, reply.samplesUsed)
        assertArrayEquals(bytes, reply.bytes)
        val call = fake.requests.single()
        assertEquals(CallMethod.GET, call.method)
        assertEquals("$TRAINING_BASE/v1/training/jobs/job-1/model?kind=wake", call.url)
        assertEquals(listOf("Authorization" to "Bearer $TRAINING_TOKEN"), call.headers)
        assertEquals("the reply cap is the contract's 32 MiB model cap", 33_554_432L, call.limits.maxReplyBytes)
        assertTrue("the reply must be closed", fake.streamClosed)
    }

    @Test
    fun `the declared values are passed on unchecked so the client's verifier judges them`() {
        fake.stream(200, bytes, headers(sha256 = "AB".repeat(32), size = "299", used = "0"))
        val reply = ok(server.downloadModel(JobId("job-1"), PhraseKind.SEND))
        assertEquals("AB".repeat(32), reply.sha256)
        assertEquals(299L, reply.sizeBytes)
        assertEquals(0, reply.samplesUsed)
        assertEquals("$TRAINING_BASE/v1/training/jobs/job-1/model?kind=send", fake.requests.single().url)
    }

    @Test
    fun `a missing repeated or malformed header is Refused and the reply is closed`() {
        val bad = listOf(
            headers(sha256 = null), headers(size = null), headers(used = null),
            headers(size = "-1"), headers(size = "3e2"), headers(used = "twenty"), headers(size = "+300"),
            headers(used = "99999999999"), headers() + ("X-Model-Sha256" to sha),
        )
        for (h in bad) {
            fake.streamClosed = false
            fake.stream(200, bytes, h)
            assertEquals("headers $h", TrainingResult.Refused, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
            assertTrue("the reply must be closed for headers $h", fake.streamClosed)
        }
    }

    @Test
    fun `a declared size over 32 MiB is TooLarge`() {
        fake.stream(200, bytes, headers(size = "33554433"))
        assertEquals(TrainingResult.TooLarge, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
    }

    @Test
    fun `an error status maps like the other calls and the reply is closed`() {
        val table = listOf(401 to TrainingResult.NotSignedIn, 404 to TrainingResult.Refused, 429 to TrainingResult.Unavailable, 503 to TrainingResult.Unavailable)
        for ((status, expected) in table) {
            fake.streamClosed = false
            fake.stream(status, "{}".toByteArray(), emptyList())
            assertEquals("status $status", expected, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
            assertTrue("the reply must be closed after $status", fake.streamClosed)
        }
    }

    @Test
    fun `a body over its cap is TooLarge, another refusal Refused and a lost connection Network`() {
        fake.failOpen(HttpRefusal(HttpRefusalReason.REPLY_TOO_LARGE))
        assertEquals(TrainingResult.TooLarge, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
        fake.failOpen(HttpRefusal(HttpRefusalReason.LENGTH_MISMATCH))
        assertEquals(TrainingResult.Refused, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
        fake.failOpen(IOException("reset"))
        assertEquals(TrainingResult.Network, server.downloadModel(JobId("job-1"), PhraseKind.WAKE))
    }
}
