package dev.breaker.server.whisper.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

// The kind member of a live answer is read from the top-level object and must be exactly "session" or "agent".
// Each refused body below gets Unavailable, which the routes answer with 503; none of them becomes a Live answer
// with a guessed kind. Built like HttpTokenCheckAccountIdTest: a com.sun.net.httpserver.HttpServer on 127.0.0.1:0.
internal class HttpTokenCheckKindTest {

    private val key = "test-key"
    private val token = "tok-abc"

    private lateinit var server: HttpServer
    private var replyBody: String = ""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val handler = object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val bytes = replyBody.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.createContext("/internal/v1/token/use", handler)
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun answer(): TokenAnswer {
        val client = HttpTokenCheck("http://127.0.0.1:${server.address.port}", key, Duration.ofSeconds(3), Duration.ofSeconds(5))
        return runBlocking { client.use(token) }
    }

    @Test
    fun `a 200 answer without a kind member is unavailable, not read as session`() {
        replyBody = "{\"account_id\":7,\"role\":\"user\"}"
        assertEquals("a missing kind must be refused", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `an empty kind is unavailable`() {
        replyBody = "{\"account_id\":7,\"kind\":\"\",\"role\":\"user\"}"
        assertEquals("an empty kind must be refused", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `a kind in another case is unavailable`() {
        replyBody = "{\"account_id\":7,\"kind\":\"Agent\",\"role\":\"user\"}"
        assertEquals("Agent is not the exact word agent", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `a kind that is another word is unavailable`() {
        replyBody = "{\"account_id\":7,\"kind\":\"service\",\"role\":\"user\"}"
        assertEquals("service is neither session nor agent", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `a kind that appears only inside another member is unavailable`() {
        replyBody = "{\"account_id\":7,\"role\":\"user\",\"meta\":{\"kind\":\"agent\"}}"
        assertEquals("a kind inside a nested member is not the top-level kind", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `kind session is live as session`() {
        replyBody = "{\"account_id\":7,\"kind\":\"session\",\"role\":\"user\"}"
        assertEquals("kind session stays session", TokenAnswer.Live(7, "session"), answer())
    }

    @Test
    fun `kind agent is live as agent`() {
        replyBody = "{\"account_id\":7,\"kind\":\"agent\",\"role\":\"user\"}"
        assertEquals("kind agent stays agent", TokenAnswer.Live(7, "agent"), answer())
    }
}
