package dev.breaker.server.whisper.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

// The token-check client never follows a redirect. The first address answers 302 with a Location that names a second
// fake server; the answer must be Unavailable and the second server must see no request at all.
internal class HttpTokenCheckNoFollowPolicyTest {

    private val key = "test-key"
    private val token = "tok-abc"

    @Test(timeout = 20_000)
    fun `a redirect answer from the token check is unavailable and its target is never asked`() {
        val target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val targetHits = AtomicInteger(0)
        target.createContext("/internal/v1/token/use") { exchange ->
            targetHits.incrementAndGet()
            val bytes = "{\"account_id\":7,\"kind\":\"session\",\"role\":\"user\"}".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        target.start()
        val redirecting = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val firstHits = AtomicInteger(0)
        redirecting.createContext("/internal/v1/token/use") { exchange ->
            firstHits.incrementAndGet()
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${target.address.port}/internal/v1/token/use")
            exchange.sendResponseHeaders(302, 0)
            exchange.responseBody.use { }
        }
        redirecting.start()
        try {
            val answer = runBlocking {
                HttpTokenCheck("http://127.0.0.1:${redirecting.address.port}", key).use(token)
            }
            assertEquals("a 302 answer is not followed: it is unavailable", TokenAnswer.Unavailable, answer)
            assertEquals("the first address was asked exactly once", 1, firstHits.get())
            assertEquals("the redirect target got no request", 0, targetHits.get())
        } finally {
            redirecting.stop(0)
            target.stop(0)
        }
    }
}
