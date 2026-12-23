package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** A loopback server that answers every request with one status and records the path and the Authorization header. */
private class FakeForwarder(private val status: Int) : Closeable {
    val paths = CopyOnWriteArrayList<String>()
    val authorizations = CopyOnWriteArrayList<String?>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val baseUrl: String

    init {
        server.createContext("/") { exchange ->
            paths.add(exchange.requestURI.path)
            authorizations.add(exchange.requestHeaders.getFirst("Authorization"))
            exchange.sendResponseHeaders(status, -1L)
            exchange.close()
        }
        server.start()
        baseUrl = "http://" + InetAddress.getLoopbackAddress().hostAddress + ":" + server.address.port
    }

    override fun close() {
        server.stop(0)
    }
}

internal class ForwarderHealthCheckTest {

    private fun check(config: DownstreamConfig): ForwarderHealthState =
        runBlocking { ForwarderHealthCheck(config).check() }

    @Test
    fun `a 200 answer from the forwarder is reachable and the health path is asked`() {
        FakeForwarder(200).use { fake ->
            assertEquals(ForwarderHealthState.REACHABLE, check(DownstreamConfig(baseUrl = fake.baseUrl)))
            assertEquals(listOf("/health"), fake.paths)
        }
    }

    @Test
    fun `a trailing slash on the forwarder URL is trimmed before the health path is added`() {
        FakeForwarder(200).use { fake ->
            assertEquals(ForwarderHealthState.REACHABLE, check(DownstreamConfig(baseUrl = fake.baseUrl + "/")))
            assertEquals(listOf("/health"), fake.paths)
        }
    }

    @Test
    fun `a 401 answer is key refused`() {
        FakeForwarder(401).use { fake ->
            assertEquals(ForwarderHealthState.KEY_REFUSED, check(DownstreamConfig(baseUrl = fake.baseUrl)))
        }
    }

    @Test
    fun `a 403 answer is key refused`() {
        FakeForwarder(403).use { fake ->
            assertEquals(ForwarderHealthState.KEY_REFUSED, check(DownstreamConfig(baseUrl = fake.baseUrl)))
        }
    }

    @Test
    fun `a 500 answer is not reachable and is not counted as success`() {
        FakeForwarder(500).use { fake ->
            assertEquals(ForwarderHealthState.NOT_REACHABLE, check(DownstreamConfig(baseUrl = fake.baseUrl)))
        }
    }

    @Test
    fun `a 404 answer is not reachable and is not counted as success`() {
        FakeForwarder(404).use { fake ->
            assertEquals(ForwarderHealthState.NOT_REACHABLE, check(DownstreamConfig(baseUrl = fake.baseUrl)))
        }
    }

    @Test
    fun `nothing listening is not reachable`() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val baseUrl = "http://" + InetAddress.getLoopbackAddress().hostAddress + ":" + port
        assertEquals(ForwarderHealthState.NOT_REACHABLE, check(DownstreamConfig(baseUrl = baseUrl)))
    }

    @Test
    fun `the held key is sent as a bearer header on the health call`() {
        FakeForwarder(200).use { fake ->
            assertEquals(
                ForwarderHealthState.REACHABLE,
                check(DownstreamConfig(baseUrl = fake.baseUrl, apiKey = "held-key")),
            )
            assertEquals(listOf("Bearer held-key"), fake.authorizations)
        }
    }

    @Test
    fun `a key refused by the forwarder is the key that got sent`() {
        FakeForwarder(401).use { fake ->
            assertEquals(
                ForwarderHealthState.KEY_REFUSED,
                check(DownstreamConfig(baseUrl = fake.baseUrl, apiKey = "held-key")),
            )
            assertEquals(listOf("Bearer held-key"), fake.authorizations)
        }
    }

    @Test
    fun `no authorization header is sent when no key is held`() {
        FakeForwarder(200).use { fake ->
            assertEquals(ForwarderHealthState.REACHABLE, check(DownstreamConfig(baseUrl = fake.baseUrl)))
            assertEquals(listOf<String?>(null), fake.authorizations)
        }
    }

    @Test
    fun `a blank held key is not sent`() {
        FakeForwarder(200).use { fake ->
            assertEquals(ForwarderHealthState.REACHABLE, check(DownstreamConfig(baseUrl = fake.baseUrl, apiKey = "   ")))
            assertEquals(listOf<String?>(null), fake.authorizations)
        }
    }
}
