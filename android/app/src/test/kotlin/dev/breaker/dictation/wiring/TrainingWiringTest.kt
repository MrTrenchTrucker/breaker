package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.http.CallMethod
import dev.breaker.dictation.training.client.FetchResult
import dev.breaker.dictation.training.client.StartResult
import dev.breaker.dictation.training.client.StoreResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/** The training component end to end over a scripted transport: the folder, no traffic at build, start, fetch. */
class TrainingWiringTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fake = TrainingFakeTransport()

    private fun component(filesDir: File): TrainingComponent =
        TrainingComponent(filesDir, fake, { TRAINING_BASE }, { trainingSession() })

    @Test
    fun `building the component writes no file and sends nothing`() {
        val filesDir = tmp.newFolder("files")
        component(filesDir)
        assertTrue("no request may be sent when the component is built", fake.requests.isEmpty())
        assertEquals("no file may be written when the component is built", 0, filesDir.list()!!.size)
    }

    @Test
    fun `samples are stored under the training folder of the files directory`() {
        val filesDir = tmp.newFolder("files")
        val parts = component(filesDir)
        val put = parts.store.put(PhraseKind.WAKE, FloatArray(8_000) { 0.1f })
        val id = (put as StoreResult.Ok).value
        assertTrue("the sample must be at training/wake/<id>.wav under the files directory", File(filesDir, "training/wake/$id.wav").isFile)
        assertTrue("a sample is never sent when it is stored", fake.requests.isEmpty())
    }

    @Test
    fun `a start uploads every sample through the transport and then starts the job`() {
        val parts = component(tmp.newFolder("files"))
        for (kind in PhraseKind.entries) repeat(10) { parts.store.put(kind, FloatArray(8_000) { 0.1f }) }
        repeat(20) { fake.reply(200) }
        fake.reply(202, """{"job_id":"job-1","state":"queued"}""")

        assertEquals(StartResult.Started(20), parts.client.startTraining())

        val uploads = fake.requests.filter { it.method == CallMethod.PUT }
        assertEquals(20, uploads.size)
        assertEquals(10, uploads.count { it.url.contains("/v1/training/samples/wake/") })
        assertEquals(10, uploads.count { it.url.contains("/v1/training/samples/send/") })
        assertEquals("$TRAINING_BASE/v1/training/jobs", fake.requests.last().url)
        assertTrue("every uploaded sample is deleted on the phone", parts.store.list(PhraseKind.WAKE).isEmpty())
    }

    @Test
    fun `a checked model reaches the PhraseTraining port and a tampered one does not`() {
        val parts = component(tmp.newFolder("files"))
        for (kind in PhraseKind.entries) repeat(10) { parts.store.put(kind, FloatArray(8_000) { 0.1f }) }
        repeat(20) { fake.reply(200) }
        fake.reply(202, """{"job_id":"job-1","state":"queued"}""")
        parts.client.startTraining()

        val model = ByteArray(1_000) { (it % 13).toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
        val headers = listOf("X-Model-Sha256" to digest, "X-Model-Size-Bytes" to "1000", "X-Model-Samples-Used" to "20")
        fake.stream(200, model, headers)
        val installed = parts.phraseTraining.downloadModel(PhraseKind.SEND)
        assertNotNull("a model that matches its digest is handed on", installed)
        assertArrayEquals(model, installed!!.model.bytes)

        val tampered = model.copyOf().also { it[0] = 99 }
        fake.stream(200, tampered, headers)
        assertEquals(null, parts.phraseTraining.downloadModel(PhraseKind.WAKE))
        fake.stream(200, tampered, headers)
        assertFalse("a tampered model is never Ready", parts.client.fetchModel() is FetchResult.Ready)
    }
}
