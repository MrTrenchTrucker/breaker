package dev.breaker.server.syncapi.accountdelete

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY = "test-service-key"
private const val ERASED = """{"status":"erased"}"""

/** The call to a server part, against a real listener on the loopback address. */
internal class EraseClientTest {

    private val servers = ArrayList<HttpServer>()

    private class Part(val url: String, val requests: MutableList<String>)

    /** Answers call number n (from 1) with [answer]`(n)`: status and body. */
    private fun part(location: String? = null, answer: (Int) -> Pair<Int, String>): Part {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val requests: MutableList<String> = Collections.synchronizedList(ArrayList())
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val key = exchange.requestHeaders.getFirst("X-Service-Key")
            requests.add("${exchange.requestMethod} ${exchange.requestURI.path} $key $body")
            val (status, text) = answer(requests.size)
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (location != null) exchange.responseHeaders.add("Location", location)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        servers.add(server)
        return Part("http://127.0.0.1:${server.address.port}/internal/v1/account-erase", requests)
    }

    @After
    fun stop() {
        for (server in servers) server.stop(0)
    }

    private fun client(url: String?, key: String = KEY) = EraseClient(url, key, pause = Duration.ofMillis(5))

    private fun erase(client: EraseClient, gone: Boolean = false): Boolean = runBlocking { client.erase(7, gone) }

    @Test(timeout = 30_000)
    fun `the request carries the path the key and the two members`() {
        val part = part { 200 to ERASED }
        assertTrue(erase(client(part.url), gone = true))
        assertEquals(
            listOf("""POST /internal/v1/account-erase $KEY {"account_id":7,"gone":true}"""),
            part.requests,
        )
    }

    @Test(timeout = 30_000)
    fun `another status or another body is no answer after three tries`() {
        val answers = listOf(503 to ERASED, 202 to ERASED, 200 to """{"status":"finishing"}""", 200 to "", 401 to "{}")
        for (answer in answers) {
            val part = part { answer }
            assertFalse("$answer", erase(client(part.url)))
            assertEquals("$answer", 3, part.requests.size)
        }
    }

    @Test(timeout = 30_000)
    fun `a part that is down and then up is reached by a later try`() {
        val part = part { if (it < 3) 503 to "" else 200 to ERASED }
        assertTrue(erase(client(part.url)))
        assertEquals(3, part.requests.size)
    }

    @Test(timeout = 30_000)
    fun `a redirect is not followed`() {
        val elsewhere = part { 200 to ERASED }
        val part = part(location = elsewhere.url) { 307 to "" }
        assertFalse(erase(client(part.url)))
        assertTrue("the key went nowhere else", elsewhere.requests.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `a part that takes the connection and never answers ends at the time limit`() {
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { silent ->
            val client = EraseClient(
                "http://127.0.0.1:${silent.localPort}/internal/v1/account-erase",
                KEY,
                tries = 2,
                whole = Duration.ofMillis(300),
                pause = Duration.ofMillis(5),
            )
            assertFalse(erase(client))
        }
    }

    @Test(timeout = 30_000)
    fun `no address is no answer`() {
        assertFalse(erase(client(null)))
    }

    @Test(timeout = 30_000)
    fun `without a service key nothing is sent`() {
        val part = part { 200 to ERASED }
        for (key in listOf("", "   ")) assertFalse("'$key'", erase(client(part.url, key)))
        assertTrue(part.requests.isEmpty())
    }
}
