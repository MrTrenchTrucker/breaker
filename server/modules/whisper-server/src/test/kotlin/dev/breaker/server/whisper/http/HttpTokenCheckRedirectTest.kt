package dev.breaker.server.whisper.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The token-check client does not follow a redirect: a redirect answer (301, 302, 307 or 308) is Unavailable,
 *  and the location it names is never asked. Pins the client's redirect policy (the JDK default, no redirect). */
internal class HttpTokenCheckRedirectTest {

    private val key = "test-key"
    private val token = "tok-abc"
    private lateinit var target: HttpServer
    private val targetHits = AtomicInteger(0)

    @Before
    fun startTarget() {
        target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        target.createContext("/internal/v1/token/use") { exchange ->
            targetHits.incrementAndGet()
            val body = "{\"account_id\":7,\"kind\":\"session\",\"role\":\"user\"}".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        target.start()
    }

    @After
    fun stopTarget() {
        target.stop(0)
    }

    // Starts an origin that answers [status] with a Location to the target, asks it once, and stops it.
    private fun unavailableForRedirect(status: Int): TokenAnswer {
        val origin = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        origin.createContext("/internal/v1/token/use") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${target.address.port}/internal/v1/token/use")
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
        }
        origin.start()
        try {
            return runBlocking {
                HttpTokenCheck("http://127.0.0.1:${origin.address.port}", key).use(token)
            }
        } finally {
            origin.stop(0)
        }
    }

    private fun assertRedirectIsUnavailable(status: Int) {
        val answer = unavailableForRedirect(status)
        assertEquals("a $status redirect answer is Unavailable, it is not followed", TokenAnswer.Unavailable, answer)
        assertEquals("the redirect target of a $status answer received no request", 0, targetHits.get())
    }

    @Test
    fun `a 301 answer is unavailable and the redirect target is never asked`() {
        assertRedirectIsUnavailable(301)
    }

    @Test
    fun `a 302 answer is unavailable and the redirect target is never asked`() {
        assertRedirectIsUnavailable(302)
    }

    @Test
    fun `a 307 answer is unavailable and the redirect target is never asked`() {
        assertRedirectIsUnavailable(307)
    }

    @Test
    fun `a 308 answer is unavailable and the redirect target is never asked`() {
        assertRedirectIsUnavailable(308)
    }
}
