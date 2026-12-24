package dev.breaker.server.whisper.worker

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The guard on the way from a target to the call: an address saved on the page is guarded for a job and for the
 * check, the environment's address is not. The names come from MadeUpNames.kt; speech-line.test leads to loopback,
 * where the fake listens, and to a link-local address.
 */
internal class SavedAddressGuardTest {

    private val service = LoopbackService.speech("hello")

    @Before
    fun nameTheEnvironment() {
        requireCheckedResolver(setOf(ENVIRONMENT_NAME))
    }

    @After
    fun close() {
        service.close()
        requireCheckedResolver(emptySet())
    }

    private fun job(target: DownstreamConfig): ForwardOutcome = runBlocking {
        withTimeout(30_000L) {
            HttpTranscriptionForwarder(DownstreamConfig(baseUrl = "http://unused.example"))
                .forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1, target = target))
        }
    }

    private fun check(target: DownstreamConfig): ForwarderHealthState = runBlocking {
        withTimeout(30_000L) { ForwarderHealthCheck(target).check() }
    }

    private fun assertRefused(target: DownstreamConfig) {
        val outcome = job(target)
        assertTrue("whisper-server: a job to ${target.baseUrl} must fail, was $outcome", outcome is ForwardOutcome.Failure)
        assertEquals("whisper-server: the transcription service is unreachable", (outcome as ForwardOutcome.Failure).reason)
        assertEquals(ForwarderHealthState.NOT_REACHABLE, check(target))
    }

    @Test
    fun `the environment's name is called as it is and the same name saved on the page is refused`() {
        val environment = DownstreamConfig(baseUrl = "http://$ENVIRONMENT_NAME:${service.port}")

        assertTrue("whisper-server: the environment's service is called", job(environment) is ForwardOutcome.Success)
        assertEquals(ForwarderHealthState.REACHABLE, check(environment))
        val host = "$ENVIRONMENT_NAME:${service.port}"
        assertEquals("whisper-server: the name is sent as written", listOf(host, host), service.requests.map { it.header("Host") })

        service.requests.clear()
        assertRefused(environment.copy(checked = true))
        assertEquals("whisper-server: nothing may arrive for the saved address", 0, service.requests.size)
    }

    @Test
    fun `a saved literal address that is refused gets no call and an environment one does`() {
        for (host in listOf("169.254.1.1", "0.0.0.0", "[fe80::1]", "[::ffff:169.254.1.1]")) {
            val saved = DownstreamConfig(baseUrl = "http://$host:8000/", checked = true)
            assertNull("whisper-server: $host saved on the page", saved.callAddress("/health"))
            assertEquals(
                "whisper-server: $host in the environment",
                URI.create("http://$host:8000/health"),
                saved.copy(checked = false).callAddress("/health"),
            )
        }
        // The one refused literal that would stay on this machine if the guard let it through.
        assertRefused(DownstreamConfig(baseUrl = "http://0.0.0.0:${service.port}", checked = true))
        assertEquals("whisper-server: nothing may arrive", 0, service.requests.size)
    }

    @Test
    fun `a saved loopback or private address is allowed`() {
        val saved = DownstreamConfig(baseUrl = service.baseUrl, checked = true)
        assertTrue(job(saved) is ForwardOutcome.Success)
        assertEquals(ForwarderHealthState.REACHABLE, check(saved))
        assertEquals(
            URI.create("http://192.168.1.20:8000/v1/models"),
            DownstreamConfig(baseUrl = "http://192.168.1.20:8000", checked = true).callAddress("/v1/models"),
        )
    }

    @Test
    fun `a proxy of the process is not used by a job, a check or the question to sync-api`() {
        LoopbackService { LoopbackAnswer(200, "{\"saved\":false}") }.use { proxy ->
            val everythingToProxy = object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> =
                    listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port)))

                override fun connectFailed(uri: URI, address: SocketAddress, failure: IOException) = Unit
            }
            val before = ProxySelector.getDefault()
            ProxySelector.setDefault(everythingToProxy)
            try {
                job(DownstreamConfig(baseUrl = service.baseUrl))
                check(DownstreamConfig(baseUrl = service.baseUrl))
                runBlocking { withTimeout(30_000L) { HttpSettingReader(service.baseUrl, "service-key").read() } }
            } finally {
                ProxySelector.setDefault(before)
            }
            assertEquals("whisper-server: a proxy would look the name up unchecked", emptyList<String>(), proxy.paths())
            assertEquals(3, service.requests.size)
        }
    }

    private companion object {
        const val ENVIRONMENT_NAME = "speech-line.test"
    }
}
