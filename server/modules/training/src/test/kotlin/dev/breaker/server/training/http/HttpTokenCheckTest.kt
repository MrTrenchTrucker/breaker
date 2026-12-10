package dev.breaker.server.training.http

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** HttpTokenCheck against a stand-in for sync-api's internal listener. */
class HttpTokenCheckTest {
    private lateinit var server: HttpServer
    private val status = AtomicReference(200)
    private val body = AtomicReference("""{"account_id":7,"kind":"session","role":"user"}""")
    private val seenPath = AtomicReference<String?>()
    private val seenKey = AtomicReference<String?>()
    private val seenToken = AtomicReference<String?>()

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/internal/v1/token/") { ex ->
            seenPath.set(ex.requestURI.path)
            seenKey.set(ex.requestHeaders.getFirst("X-Service-Key"))
            seenToken.set(ex.requestHeaders.getFirst("X-Presented-Token"))
            val bytes = body.get().toByteArray()
            ex.sendResponseHeaders(status.get(), bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun check() = HttpTokenCheck("http://127.0.0.1:${server.address.port}/", "svc-key")

    @Test
    fun a_live_answer_carries_the_account_and_kind_and_the_headers_are_sent() = runBlocking {
        assertEquals(TokenAnswer.Live(7, "session"), check().use("tok-1"))
        assertEquals("/internal/v1/token/use", seenPath.get())
        assertEquals("svc-key", seenKey.get())
        assertEquals("tok-1", seenToken.get())
        check().peek("tok-1")
        assertEquals("/internal/v1/token/peek", seenPath.get())
    }

    @Test
    fun an_agent_kind_is_passed_on_so_the_route_can_refuse_it() = runBlocking {
        body.set("""{"account_id":7,"kind":"agent","role":"user"}""")
        assertEquals(TokenAnswer.Live(7, "agent"), check().use("tok-1"))
    }

    @Test
    fun a_401_is_not_live_and_anything_else_is_unavailable() = runBlocking {
        status.set(401)
        assertEquals(TokenAnswer.NotLive, check().use("tok-1"))
        status.set(403)
        assertEquals(TokenAnswer.Unavailable, check().use("tok-1"))
        status.set(200)
        body.set("""{"kind":"session"}""")
        assertEquals("no account id", TokenAnswer.Unavailable, check().use("tok-1"))
        body.set("""{"account_id":7}""")
        assertEquals("no kind is not a session", TokenAnswer.Unavailable, check().use("tok-1"))
        body.set("""{"account_id":7,"kind":"session","pad":"${"x".repeat(5000)}"}""")
        assertEquals("an oversized answer", TokenAnswer.Unavailable, check().use("tok-1"))
    }

    @Test
    fun a_token_that_is_not_visible_ascii_never_leaves_the_process() = runBlocking {
        assertEquals(TokenAnswer.NotLive, check().use("bad token"))
        assertEquals(null, seenPath.get())
    }

    @Test
    fun an_unreachable_sync_api_is_unavailable() = runBlocking {
        val port = server.address.port
        server.stop(0)
        assertEquals(TokenAnswer.Unavailable, HttpTokenCheck("http://127.0.0.1:$port/", "svc-key").use("tok-1"))
    }
}
