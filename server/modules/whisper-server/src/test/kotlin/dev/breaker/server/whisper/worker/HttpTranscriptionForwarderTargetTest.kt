package dev.breaker.server.whisper.worker

import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A request that names a target is sent there with everything the target says; the forwarder's own config stays out of it. */
internal class HttpTranscriptionForwarderTargetTest {

    private val own = LoopbackService.speech("own")
    private val other = LoopbackService.speech("other")
    private val forwarder = HttpTranscriptionForwarder(
        DownstreamConfig(baseUrl = own.baseUrl, apiKey = "key-of-own", model = "model-of-own", wordTimestamps = true),
    )

    @After
    fun close() {
        own.close()
        other.close()
    }

    private fun forward(target: DownstreamConfig?): ForwardOutcome = runBlocking {
        withTimeout(30_000L) { forwarder.forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1, target = target)) }
    }

    private fun reasonOf(target: DownstreamConfig?): String {
        val outcome = forward(target)
        assertTrue("whisper-server: the call must end in a failure, was $outcome", outcome is ForwardOutcome.Failure)
        return (outcome as ForwardOutcome.Failure).reason
    }

    @Test
    fun `address, key, model and word flag come from the target`() {
        val target = DownstreamConfig(baseUrl = other.baseUrl, apiKey = "key-of-other", model = "model-of-other")

        assertTrue(forward(target) is ForwardOutcome.Success)

        assertEquals("whisper-server: the own service gets nothing", 0, own.requests.size)
        val sent = other.requests.single()
        assertEquals("/v1/audio/transcriptions", sent.path)
        assertEquals("Bearer key-of-other", sent.header("Authorization"))
        assertTrue("whisper-server: the model of the target: ${sent.body}", sent.body.contains("\r\n\r\nmodel-of-other\r\n"))
        assertFalse("whisper-server: the word flag of the target", sent.body.contains("timestamp_granularities"))
        assertFalse("whisper-server: nothing of the own config", sent.everything().contains("of-own"))
    }

    @Test
    fun `a target without a key gets no Authorization header`() {
        assertTrue(forward(DownstreamConfig(baseUrl = other.baseUrl)) is ForwardOutcome.Success)
        assertNull(other.requests.single().header("Authorization"))
    }

    @Test
    fun `the timeout comes from the target`() {
        val held = CountDownLatch(1)
        other.answer = { LoopbackAnswer(200, "{\"text\":\"late\"}", holdBefore = held) }
        val reason = try {
            reasonOf(DownstreamConfig(baseUrl = other.baseUrl, requestTimeout = Duration.ofSeconds(1)))
        } finally {
            held.countDown()
        }
        assertEquals("whisper-server: the transcription service timed out", reason)
    }

    @Test
    fun `without a target the own config is used`() {
        assertTrue(forward(null) is ForwardOutcome.Success)

        val sent = own.requests.single()
        assertEquals("Bearer key-of-own", sent.header("Authorization"))
        assertTrue(sent.body.contains("\r\n\r\nmodel-of-own\r\n"))
        assertTrue(sent.body.contains("timestamp_granularities"))
    }

    @Test
    fun `an address or a key that cannot be sent is a plain failure that names neither`() {
        val unusable = listOf(
            DownstreamConfig(baseUrl = "http://whisper_server:8080", apiKey = "key-of-other"),
            DownstreamConfig(baseUrl = "http://not a host", apiKey = "key-of-other"),
            DownstreamConfig(baseUrl = "ftp://speech.example", apiKey = "key-of-other"),
            DownstreamConfig(baseUrl = other.baseUrl, apiKey = "key-of-other\nX-More: 1"),
        )
        for (config in unusable) {
            for (target in listOf(config, config.copy(checked = true))) {
                assertEquals(
                    "whisper-server: the address or the key of the transcription service cannot be used",
                    reasonOf(target),
                )
            }
        }
        assertEquals("whisper-server: nothing may be sent", 0, other.requests.size + own.requests.size)
    }

    @Test
    fun `a redirect is a failure and its target gets neither the audio nor the key`() {
        other.answer = { LoopbackAnswer(302, headers = mapOf("Location" to own.baseUrl + "/v1/audio/transcriptions")) }

        val reason = reasonOf(DownstreamConfig(baseUrl = other.baseUrl, apiKey = "key-of-other"))

        assertEquals("whisper-server: the transcription service returned HTTP 302", reason)
        assertEquals("whisper-server: the address of the redirect is never asked", 0, own.requests.size)
    }
}
