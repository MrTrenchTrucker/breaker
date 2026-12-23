package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.training.client.TrainingResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An upload is Ok only when a 200 carries the server's receipt for that very sample. The receipt is the shared example
 * the server's route is held to ([TrainingReceiptExample]). Typed fakes only; not tried on a phone.
 */
class HttpTrainingServerReceiptTest {
    private val transport = ScriptedTrainingTransport()
    private val receipt: String = TrainingReceiptExample.body

    /** Uploads the sample of the shared example and answers what the phone makes of [body]. */
    private fun answerTo(body: String, status: Int = 200): TrainingResult<Unit> {
        transport.reply = BytesReply(status, body.toByteArray(Charsets.UTF_8))
        return HttpTrainingServer(transport, { trainingSession() }, { true })
            .uploadSample(PhraseKind.WAKE, TrainingReceiptExample.ID, ByteArray(TrainingReceiptExample.SIZE))
    }

    private fun swapped(from: String, to: String): String = TrainingReceiptExample.swap(receipt, from, to)

    @Test
    fun `the receipt the server writes for this sample is Ok`() {
        assertEquals("app: the server's own receipt did not answer Ok", TrainingResult.Ok(Unit), answerTo(receipt))
    }

    @Test
    fun `a 200 that is no receipt is unavailable`() {
        val bodies = listOf(
            "",
            " ",
            "ok",
            "<!DOCTYPE html><html><body>Sign in to use this network</body></html>",
            "{}",
            "{\"status\":\"ok\"}",
            "{\"error\":\"unauthorized\"}",
            "[$receipt]",
            "$receipt$receipt",
            "$receipt<!-- page -->",
            receipt.dropLast(1),
        )
        for (body in bodies) {
            assertEquals("app: the 200 with the body '$body' counted as stored", TrainingResult.Unavailable, answerTo(body))
        }
    }

    @Test
    fun `a receipt of another sample, another kind or another size is unavailable`() {
        val bodies = listOf(
            swapped("\"sample-0001\"", "\"sample-0002\""),
            swapped("\"wake\"", "\"send\""),
            swapped(":64044,", ":64043,"),
            swapped(":64044,", ":\"64044\","),
        )
        for (body in bodies) {
            assertEquals("app: the receipt $body counted for another sample", TrainingResult.Unavailable, answerTo(body))
        }
    }

    @Test
    fun `a receipt with a field left out, repeated or with no stored sample is unavailable`() {
        val bodies = listOf(
            swapped("\"sample_id\":\"sample-0001\",", ""),
            swapped("\"kind\":\"wake\",", ""),
            swapped("\"size_bytes\":64044,", ""),
            swapped(",\"count\":1", ""),
            swapped("\"count\":1", "\"count\":0"),
            swapped("\"count\":1", "\"count\":1,\"count\":1"),
        )
        for (body in bodies) {
            assertEquals("app: the receipt $body counted as stored", TrainingResult.Unavailable, answerTo(body))
        }
    }

    @Test
    fun `a further field and a higher count are allowed in the receipt`() {
        assertEquals("app: a further field broke the receipt", TrainingResult.Ok(Unit), answerTo(swapped("}", ",\"kept\":true,\"note\":\"x\"}")))
        assertEquals("app: a higher count broke the receipt", TrainingResult.Ok(Unit), answerTo(swapped("\"count\":1", "\"count\":20")))
    }

    @Test
    fun `the receipt under another status answers by the status`() {
        val expected = mapOf(
            201 to TrainingResult.Unavailable,
            202 to TrainingResult.Unavailable,
            302 to TrainingResult.Unavailable,
            401 to TrainingResult.NotSignedIn,
            409 to TrainingResult.Refused,
            413 to TrainingResult.TooLarge,
        )
        for ((status, answer) in expected) {
            assertEquals("app: the receipt under $status answered wrong", answer, answerTo(receipt, status))
        }
    }

    @Test
    fun `a body that is too long is unavailable and never says that the recording is too large`() {
        assertEquals("app: a receipt in a body over the reader's cap counted as stored", TrainingResult.Unavailable, answerTo(receipt + " ".repeat(4096)))
        assertEquals("app: the reply cap of an upload changed", 65_536L, transport.sent.last().limits.maxReplyBytes)
        transport.failure = HttpRefusal(HttpRefusalReason.REPLY_TOO_LARGE)
        assertEquals("app: a page over the reply cap did not answer unavailable", TrainingResult.Unavailable, answerTo(receipt))
    }
}
