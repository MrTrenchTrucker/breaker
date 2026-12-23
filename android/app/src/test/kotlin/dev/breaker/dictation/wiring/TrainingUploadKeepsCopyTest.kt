package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.port.IdSource
import dev.breaker.dictation.core.port.WavEncoder
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpRefusal
import dev.breaker.dictation.http.HttpRefusalReason
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.training.client.SampleStore
import dev.breaker.dictation.training.client.StartResult
import dev.breaker.dictation.training.client.StoreResult
import dev.breaker.dictation.training.client.TrainingClient
import dev.breaker.dictation.training.client.TrainingFailure
import dev.breaker.dictation.ui.TrainingControl
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The phone's copy of a recording goes only on the server's receipt for that recording. The real sample store, the real
 * training client and the real server port run over a scripted transport; the receipt is the shared example the server's
 * route is held to. Not tried on a phone.
 */
class TrainingUploadKeepsCopyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val uploads: MutableList<CallRequest> = ArrayList()
    private var starts: Int = 0

    /** What the other side answers to an upload. */
    private var onUpload: (CallRequest) -> String = { "" }

    private val transport = object : HttpTransport {
        override fun send(request: CallRequest): BytesReply {
            if (request.method == CallMethod.PUT) {
                uploads.add(request)
                return BytesReply(200, onUpload(request).toByteArray(Charsets.UTF_8))
            }
            starts += 1
            return BytesReply(202, "{\"job_id\":\"job-1\",\"state\":\"queued\"}".toByteArray(Charsets.UTF_8))
        }

        override fun open(request: CallRequest): StreamReply = error("app: an upload round opens no stream")
    }

    private lateinit var store: SampleStore
    private lateinit var client: TrainingClient

    @Before
    fun recordTenOfEach() {
        var next = 0
        store = SampleStore(
            tmp.root,
            IdSource { "sample-" + (++next).toString().padStart(4, '0') },
            object : WavEncoder { override fun encode(pcm: FloatArray): ByteArray = ByteArray(TrainingReceiptExample.SIZE) },
        )
        client = TrainingClient(store, HttpTrainingServer(transport, { trainingSession() }, { true }))
        for (kind in PhraseKind.entries) {
            repeat(10) { check(store.put(kind, FloatArray(4) { 0.5f }) is StoreResult.Ok) { "app: the store did not keep the sample" } }
        }
    }

    private fun kept(): Int = PhraseKind.entries.sumOf { store.list(it).size }

    private fun confirmed(): Int = PhraseKind.entries.sumOf { store.confirmed(it).size }

    /** One training start against the answer of the test: nothing is lost and the person reads the try-later line. */
    private fun assertNothingLost(name: String) {
        val started: StartResult = client.startTraining()
        assertEquals("app: $name did not stop the round", StartResult.UploadFailed(TrainingFailure.UNAVAILABLE), started)
        assertEquals("app: $name deleted a recording from the phone", 20, kept())
        assertEquals("app: $name marked a recording as sent", 0, confirmed())
        assertEquals("app: $name started a job", 0, starts)
        assertEquals("app: $name is not told as the try-later line", TrainingControl.FAIL_TRY_LATER, startFailureOf(started))
    }

    @Test
    fun `a 200 with a sign-in page, an empty body or wrong json keeps every recording`() {
        val answers = mapOf(
            "a sign-in page" to "<!DOCTYPE html><html><body>Sign in to use this network</body></html>",
            "an empty body" to "",
            "wrong json" to "{\"status\":\"ok\"}",
            "a receipt cut short" to TrainingReceiptExample.body.dropLast(2),
        )
        for ((name, body) in answers) {
            onUpload = { body }
            assertNothingLost(name)
        }
        assertEquals("app: a round went on after an upload without a receipt", answers.size, uploads.size)
    }

    @Test
    fun `a page over the reply cap keeps every recording`() {
        onUpload = { throw HttpRefusal(HttpRefusalReason.REPLY_TOO_LARGE) }
        assertNothingLost("a page over the reply cap")
    }

    @Test
    fun `the server's own receipt lets its recording go and no other`() {
        onUpload = { TrainingReceiptExample.body }
        assertEquals("app: a receipt of another sample did not stop the round", StartResult.UploadFailed(TrainingFailure.UNAVAILABLE), client.startTraining())
        assertEquals("app: the confirmed recordings are not the one of the receipt", setOf(TrainingReceiptExample.ID), store.confirmed(PhraseKind.WAKE))
        assertEquals("app: the phone does not hold every recording but the confirmed one", (2..10).map { "sample-" + it.toString().padStart(4, '0') }, store.list(PhraseKind.WAKE))
        assertEquals("app: a recording of the other phrase went", 10, store.list(PhraseKind.SEND).size)
    }

    @Test
    fun `a round goes on after a sign-in page and ends with every recording on the server`() {
        onUpload = { "<html></html>" }
        assertNothingLost("a sign-in page")
        onUpload = { request ->
            val (kind, id) = request.url.split('/').takeLast(2)
            TrainingReceiptExample.of(kind, id, checkNotNull(request.body).size)
        }
        assertEquals("app: the round did not send every recording", StartResult.Started(20), client.startTraining())
        assertEquals("app: a confirmed recording stayed on the phone", 0, kept())
        assertEquals("app: a recording is not marked as sent", 20, confirmed())
        assertEquals("app: the round did not start one job", 1, starts)
    }
}
