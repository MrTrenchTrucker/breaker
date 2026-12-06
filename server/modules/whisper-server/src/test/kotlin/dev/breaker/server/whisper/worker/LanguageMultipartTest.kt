package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The forwarder writes a `language` part only when the job has a language. */
internal class LanguageMultipartTest {

    private lateinit var server: HttpServer
    private var receivedBody: ByteArray = ByteArray(0)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            receivedBody = exchange.requestBody.readBytes()
            val bytes = """{"text":"hello"}""".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun sentBody(language: String?): String {
        val forwarder = HttpTranscriptionForwarder(
            DownstreamConfig(baseUrl = "http://127.0.0.1:${server.address.port}", requestTimeout = Duration.ofSeconds(5)),
        )
        val outcome = runBlocking {
            withTimeout(30_000L) { forwarder.forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1, language)) }
        }
        assertTrue("whisper-server: expected Success but was $outcome", outcome is ForwardOutcome.Success)
        return String(receivedBody, Charsets.UTF_8)
    }

    @Test
    fun `a job language is sent as the language part`() {
        val body = sentBody("de")

        assertTrue(
            "whisper-server: the language part must carry the job's language",
            body.contains("Content-Disposition: form-data; name=\"language\"\r\n\r\nde\r\n"),
        )
        assertTrue(
            "whisper-server: the model and response format parts must still be present",
            body.contains("name=\"model\"\r\n\r\nwhisper-1\r\n") && body.contains("name=\"response_format\"\r\n\r\nverbose_json\r\n"),
        )
    }

    @Test
    fun `no language part is sent when the job has none`() {
        val body = sentBody(null)

        assertFalse("whisper-server: no language part may be sent for a job without one", body.contains("name=\"language\""))
    }

    @Test
    fun `a language that could forge a part is refused before any call`() {
        val forwarder = HttpTranscriptionForwarder(
            DownstreamConfig(baseUrl = "http://127.0.0.1:${server.address.port}", requestTimeout = Duration.ofSeconds(5)),
        )
        val forged = "en\r\n--x\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nother"

        val outcome = runBlocking { withTimeout(30_000L) { forwarder.forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1, forged)) } }

        assertTrue("whisper-server: a forged language must be a failure, was $outcome", outcome is ForwardOutcome.Failure)
        assertTrue("whisper-server: nothing may be sent for a forged language", receivedBody.isEmpty())
    }

    @Test
    fun `the request string form still never carries the audio`() {
        val text = ForwardRequest(7L, byteArrayOf(9, 9, 9), 2, "de").toString()

        assertTrue("whisper-server: the request must still print its id and attempt: $text", text.contains("jobId=7") && text.contains("attempt=2"))
        assertFalse("whisper-server: the request must never print its audio: $text", text.contains("[9"))
    }
}
