package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// One failed call to the transcription service is one HTTP request. The retry schedule belongs to the
// queue worker (four attempts, ten seconds apart), so a retry inside the forwarder would be a second
// request that the worker never counted.
internal class HttpTranscriptionForwarderOneRequestTest {

    private lateinit var server: HttpServer
    private val requests = AtomicInteger(0)
    private var answerCode: Int = 500

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            requests.incrementAndGet()
            exchange.requestBody.readBytes()
            val bytes = "{\"text\":\"hello\"}".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(answerCode, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun forwardOnce(): ForwardOutcome {
        val forwarder = HttpTranscriptionForwarder(
            DownstreamConfig(baseUrl = "http://127.0.0.1:${server.address.port}"),
        )
        return runBlocking {
            withTimeout(30_000L) { forwarder.forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1)) }
        }
    }

    @Test
    fun `one failed downstream call makes exactly one HTTP request for a 500 answer`() {
        answerCode = 500
        val outcome = forwardOnce()

        assertTrue("whisper-server: a 500 answer must be a failure: $outcome", outcome is ForwardOutcome.Failure)
        assertEquals(
            "whisper-server: the failure must name the 500 status",
            "whisper-server: the transcription service returned HTTP 500",
            (outcome as ForwardOutcome.Failure).reason,
        )
        assertEquals("whisper-server: the forwarder must make one request per call, with no retry inside", 1, requests.get())
    }

    @Test
    fun `one failed downstream call makes exactly one HTTP request for a 503 answer`() {
        answerCode = 503
        val outcome = forwardOnce()

        assertTrue("whisper-server: a 503 answer must be a failure: $outcome", outcome is ForwardOutcome.Failure)
        assertEquals(
            "whisper-server: the failure must name the 503 status",
            "whisper-server: the transcription service returned HTTP 503",
            (outcome as ForwardOutcome.Failure).reason,
        )
        assertEquals("whisper-server: the forwarder must make one request per call, with no retry inside", 1, requests.get())
    }
}
