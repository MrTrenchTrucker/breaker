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

// An account id must be a positive number: zero, and zero written with leading zeros, are refused like an unreadable id.
// Built like HttpTokenCheckAccountIdTest: a com.sun.net.httpserver.HttpServer on 127.0.0.1:0.
internal class HttpTokenCheckAccountZeroTest {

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
    fun `an account id of zero is unavailable`() {
        replyBody = "{\"account_id\":0,\"kind\":\"session\",\"role\":\"user\"}"
        assertEquals("account id 0 is no account", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `an account id of zero with a leading zero is unavailable`() {
        replyBody = "{\"account_id\":00,\"kind\":\"session\",\"role\":\"user\"}"
        assertEquals("account id 00 is no account", TokenAnswer.Unavailable, answer())
    }

    @Test
    fun `an account id of one is accepted`() {
        replyBody = "{\"account_id\":1,\"kind\":\"session\",\"role\":\"user\"}"
        assertEquals("account id 1 is the smallest account", TokenAnswer.Live(1, "session"), answer())
    }
}
