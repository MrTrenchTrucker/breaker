package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The forwarder's own failure reasons are stored and shown to the caller as given. A reason that holds the
// downstream address or the service key would leak both, so each failure path is checked for both. The
// style follows QueueWorkerFailureTextTest: one assertion for each thing that must not be in the text.
internal class HttpTranscriptionForwarderReasonTextTest {

    private val serviceKey = "k-SECRET-KEY-123"

    private lateinit var server: HttpServer
    private var answerCode: Int = 500
    private var answerType: String = "text/html"
    private var answerBody: String = ""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            exchange.requestBody.readBytes()
            val bytes = answerBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", answerType)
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

    private fun baseUrlOfServer(): String = "http://127.0.0.1:${server.address.port}"

    /** A port that was free a moment ago and has no listener: a connect to it is refused at once. */
    private fun closedBaseUrl(): String = "http://127.0.0.1:" + ServerSocket(0).use { it.localPort }

    private fun reasonOf(baseUrl: String, audio: ByteArray): String {
        val forwarder = HttpTranscriptionForwarder(DownstreamConfig(baseUrl = baseUrl, apiKey = serviceKey))
        val outcome = runBlocking {
            withTimeout(30_000L) { forwarder.forward(ForwardRequest(1L, audio, 1)) }
        }
        assertTrue("whisper-server: the call must end in a failure, was $outcome", outcome is ForwardOutcome.Failure)
        return (outcome as ForwardOutcome.Failure).reason
    }

    /** The reason must come from the module, and must hold neither the downstream address nor the service key. */
    private fun assertNoAddressOrKey(baseUrl: String, reason: String) {
        assertTrue("whisper-server: the reason must name the module: $reason", reason.startsWith("whisper-server: "))
        assertFalse("whisper-server: the reason must not hold the downstream address: $reason", reason.contains(baseUrl))
        assertFalse("whisper-server: the reason must not hold the downstream host: $reason", reason.contains("127.0.0.1"))
        assertFalse("whisper-server: the reason must not hold the service key: $reason", reason.contains(serviceKey))
    }

    @Test
    fun `no failure reason holds the downstream address or the service key when the answer is a 500`() {
        answerCode = 500
        answerType = "text/html"
        answerBody = "{\"text\":\"hello\"}"
        val baseUrl = baseUrlOfServer()

        assertNoAddressOrKey(baseUrl, reasonOf(baseUrl, byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `no failure reason holds the downstream address or the service key when the answer is unreadable`() {
        answerCode = 200
        answerType = "application/json"
        answerBody = "{\"invalid\": \"json\"}"
        val baseUrl = baseUrlOfServer()

        assertNoAddressOrKey(baseUrl, reasonOf(baseUrl, byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `no failure reason holds the downstream address or the service key when the connection is refused`() {
        val baseUrl = closedBaseUrl()

        assertNoAddressOrKey(baseUrl, reasonOf(baseUrl, byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `no failure reason holds the downstream address or the service key when the audio is empty`() {
        val baseUrl = baseUrlOfServer()

        assertNoAddressOrKey(baseUrl, reasonOf(baseUrl, byteArrayOf()))
    }
}
