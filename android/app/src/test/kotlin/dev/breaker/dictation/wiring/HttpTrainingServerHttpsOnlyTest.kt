package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.training.client.JobId
import dev.breaker.dictation.training.client.TrainingResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model is downloaded only over https; every other call follows the address the user configured, plain http
 * included. Typed fakes only; not tried on a phone.
 */
class HttpTrainingServerHttpsOnlyTest {
    private val transport = ScriptedTrainingTransport()
    private val job = JobId("job-1")
    private val sha = "ab".repeat(32)
    private val modelHeaders: List<Pair<String, String>> = listOf(
        "X-Model-Sha256" to sha,
        "X-Model-Size-Bytes" to "3",
        "X-Model-Samples-Used" to "15",
    )

    private fun serverAt(base: String): HttpTrainingServer =
        HttpTrainingServer(transport, { trainingSession(base = base) }, { true })

    private fun scriptModel() {
        transport.stream = trainingStream(200, modelHeaders, TrackedBody(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `a model download over plain http is refused and nothing is sent`() {
        scriptModel()
        val answer = serverAt("http://server.example").downloadModel(job, PhraseKind.WAKE)
        assertEquals("app: a model was downloaded over plain http", TrainingResult.Refused, answer)
        assertEquals("app: a request was sent for a refused download", 0, transport.sent.size)
    }

    @Test
    fun `a model download over https is sent and answers the model`() {
        scriptModel()
        val answer = serverAt("https://server.example").downloadModel(job, PhraseKind.WAKE)
        assertTrue("app: an https download did not answer a model", answer is TrainingResult.Ok<*>)
        assertEquals("app: the https download was not sent once", 1, transport.sent.size)
    }

    @Test
    fun `an https address in capital letters still downloads the model`() {
        scriptModel()
        val answer = serverAt("HTTPS://server.example").downloadModel(job, PhraseKind.SEND)
        assertTrue("app: a capital https address was refused", answer is TrainingResult.Ok<*>)
    }

    @Test
    fun `a plain http address in capital letters is refused for the model`() {
        scriptModel()
        assertEquals(
            "app: a capital plain http address downloaded a model",
            TrainingResult.Refused,
            serverAt("HTTP://server.example").downloadModel(job, PhraseKind.WAKE),
        )
        assertEquals(0, transport.sent.size)
    }

    @Test
    fun `a sample upload over the plain http server the user configured is still sent`() {
        transport.reply = BytesReply(200, TrainingReceiptExample.of("wake", "id-1", 4).toByteArray(Charsets.UTF_8))
        val answer = serverAt("http://server.example").uploadSample(PhraseKind.WAKE, "id-1", ByteArray(4))
        assertEquals("app: a sample upload over plain http was refused", TrainingResult.Ok(Unit), answer)
        assertEquals("app: the upload did not go to the configured address", "http://server.example/v1/training/samples/wake/id-1", transport.sent.single().url)
    }

    @Test
    fun `the status and the two delete calls over plain http are still sent`() {
        transport.reply = BytesReply(204, ByteArray(0))
        val server = serverAt("http://server.example")
        assertEquals(TrainingResult.Ok(Unit), server.deleteMySamples())
        assertEquals(TrainingResult.Ok(Unit), server.deleteMyModel())
        transport.reply = BytesReply(200, "{\"job_id\":\"job-1\",\"state\":\"queued\"}".toByteArray(Charsets.UTF_8))
        assertTrue("app: a status over plain http was refused", server.jobStatus(job) is TrainingResult.Ok<*>)
        assertEquals("app: a call over plain http was not sent", 3, transport.sent.size)
        assertTrue("app: a call did not follow the configured plain http address", transport.sent.all { it.url.startsWith("http://server.example/") })
    }
}
