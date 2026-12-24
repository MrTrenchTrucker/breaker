package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The real clients look up made-up names (MadeUpNames.kt) through the real check. The fake speech service listens
// on loopback, the first address of every made-up name.
internal class CheckedResolverConnectTest {

    private lateinit var server: HttpServer
    private val requests = CopyOnWriteArrayList<String>()

    @Before
    fun startTheSpeechService() {
        requireCheckedResolver(emptySet())
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.add(exchange.requestHeaders.getFirst("Host") + exchange.requestURI.path)
            exchange.requestBody.readBytes()
            val bytes = "{\"text\":\"hello\"}".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
    }

    @After
    fun stopTheSpeechService() {
        server.stop(0)
        requireCheckedResolver(emptySet())
    }

    private val port: Int get() = server.address.port

    private fun job(baseUrl: String): ForwardOutcome = runBlocking {
        withTimeout(30_000L) {
            HttpTranscriptionForwarder(DownstreamConfig(baseUrl = baseUrl)).forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1))
        }
    }

    private fun check(baseUrl: String): ForwarderHealthState = runBlocking {
        withTimeout(30_000L) { ForwarderHealthCheck(DownstreamConfig(baseUrl = baseUrl)).check() }
    }

    @Test
    fun `a job reaches a name that leads to loopback and the Host header is the name`() {
        val outcome = job("http://job-loopback.test:$port")
        assertTrue("whisper-server: the job must succeed: $outcome", outcome is ForwardOutcome.Success)
        assertEquals(listOf("job-loopback.test:$port/v1/audio/transcriptions"), requests)
    }

    @Test
    fun `a job sends nothing to a name that also leads to a link-local address`() {
        val outcome = job("http://job-mixed.test:$port")
        assertEquals("whisper-server: no request may arrive", emptyList<String>(), requests)
        val reason = (outcome as ForwardOutcome.Failure).reason
        assertFalse("whisper-server: the reason must hold no address and no name: $reason", reason.contains("169.254"))
        assertFalse("whisper-server: the reason must hold no address and no name: $reason", reason.contains("job-mixed"))
    }

    @Test
    fun `the check reaches a name that leads to loopback`() {
        assertEquals(ForwarderHealthState.REACHABLE, check("http://check-loopback.test:$port"))
        assertEquals(listOf("check-loopback.test:$port/health"), requests)
    }

    @Test
    fun `the check sends nothing to a name that also leads to a link-local address`() {
        assertEquals(ForwarderHealthState.NOT_REACHABLE, check("http://check-mixed.test:$port"))
        assertEquals("whisper-server: no request may arrive", emptyList<String>(), requests)
    }

    @Test
    fun `an environment name is let through and a saved address with that name is refused straight after`() {
        val names = setOf("speech-line.test", "sync-line.test", "3com-line.test")
        requireCheckedResolver(names)
        for (name in names) {
            requests.clear()
            val environment = "http://$name:$port"
            assertEquals("whisper-server: $name of the environment", ForwarderHealthState.REACHABLE, check(environment))
            assertEquals("whisper-server: same bytes for $name", listOf("$name:$port/health"), requests)

            // The JDK keeps the answer it gave for the environment's name.
            val saved = checkedSpelling(URI.create(environment)).toString()
            assertEquals("whisper-server: $saved as a saved address", ForwarderHealthState.NOT_REACHABLE, check(saved))
            assertTrue("whisper-server: a job to $saved must fail", job(saved) is ForwardOutcome.Failure)
            assertEquals("whisper-server: nothing more may arrive for $saved", 1, requests.size)
        }
    }

    @Test
    fun `a saved address with an environment name works when all its addresses are allowed`() {
        requireCheckedResolver(setOf("good-line.test"))
        val saved = checkedSpelling(URI.create("http://good-line.test:$port")).toString()
        assertEquals(ForwarderHealthState.REACHABLE, check(saved))
        assertEquals(listOf("Good-line.test:$port/health"), requests)
    }
}
