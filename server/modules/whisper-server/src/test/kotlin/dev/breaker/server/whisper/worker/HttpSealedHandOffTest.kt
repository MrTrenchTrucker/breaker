package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import dev.breaker.server.whisper.jobs.SealedCopy
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SAFETY_NET_MS: Long = 10_000L

internal class HttpSealedHandOffTest {

    private val key = "test-key"
    private val marker = "answer-body-marker"
    private val intakePath = "/internal/v1/pending-sealed"
    private lateinit var server: HttpServer

    private val scriptedStatus = AtomicInteger(201)
    private val blocking = AtomicBoolean(false)
    private val release = CountDownLatch(1)
    private val received = CompletableDeferred<Unit>()
    private val returned = AtomicBoolean(false)

    private val recordedMethod = AtomicReference<String?>(null)
    private val recordedPath = AtomicReference<String?>(null)
    private val recordedHeaders = AtomicReference<Map<String, List<String>>>(emptyMap())
    private val recordedBody = AtomicReference<String?>(null)
    private val redirectLocation = AtomicReference<String?>(null)
    private val targetHits = AtomicInteger(0)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(intakePath, object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                recordedMethod.set(exchange.requestMethod)
                recordedPath.set(exchange.requestURI.path)
                recordedHeaders.set(exchange.requestHeaders.toMap())
                recordedBody.set(String(exchange.requestBody.readBytes(), Charsets.UTF_8))
                if (blocking.get()) {
                    received.complete(Unit)
                    release.await(15, TimeUnit.SECONDS)
                    exchange.close()
                    return
                }
                val status = scriptedStatus.get()
                val location = redirectLocation.get()
                if (status in 301..308 && location != null) {
                    exchange.responseHeaders.add("Location", location)
                }
                if (status == 204) {
                    exchange.sendResponseHeaders(204, -1)
                } else {
                    val bytes = marker.toByteArray()
                    exchange.sendResponseHeaders(status, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
                exchange.close()
            }
        })
        server.createContext("/redirect-target", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                targetHits.incrementAndGet()
                val bytes = marker.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                exchange.close()
            }
        })
        server.start()
    }

    @After
    fun tearDown() {
        release.countDown()
        server.stop(0)
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.address.port}"

    // A port that was free a moment ago and has no listener: a connect to it is refused at once.
    private fun closedPort(): Int = ServerSocket(0).use { it.localPort }

    private fun sealedCopy(n: Long = 1L, account: Long = 7L): SealedCopy =
        SealedCopy(UUID(n, n).toString(), account, "Zm9v".repeat(17))

    private fun send(adapter: HttpSealedHandOff, copy: SealedCopy = sealedCopy()): HandOffAnswer =
        runBlocking { adapter.send(copy) }

    private fun headerValues(name: String): List<String> =
        recordedHeaders.get().entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }

    @Test
    fun `a copy is posted as a POST to the intake path with the service key once and a JSON content type`() {
        val adapter = HttpSealedHandOff(baseUrl(), key)
        assertEquals("whisper-server: a delivered copy must answer DELIVERED", HandOffAnswer.DELIVERED, send(adapter))
        assertEquals("whisper-server: the hand-off must be a POST", "POST", recordedMethod.get())
        assertEquals("whisper-server: the hand-off must use the intake path", intakePath, recordedPath.get())
        assertEquals("whisper-server: the key must be sent in the key header", listOf(key), headerValues("X-Service-Key"))
        assertEquals("whisper-server: the body must be JSON", listOf("application/json"), headerValues("Content-Type"))
        val everyValue = recordedHeaders.get().values.flatten()
        assertEquals("whisper-server: the key must appear in no other header", 1, everyValue.count { it.contains(key) })
    }

    @Test
    fun `a base address with a trailing slash posts to the same intake path`() {
        val adapter = HttpSealedHandOff(baseUrl() + "/", key)
        send(adapter)
        assertEquals("whisper-server: a trailing slash must not double the path", intakePath, recordedPath.get())
    }

    @Test
    fun `the body is exactly the three members of the intake in order with the values of the copy`() {
        val adapter = HttpSealedHandOff(baseUrl(), key)
        val copy = sealedCopy(9L, 7L)
        send(adapter, copy)
        val expected = """{"account_id":7,"job_id":"${copy.forwardId}","sealed_b64":"${copy.sealedB64}"}"""
        assertEquals("whisper-server: the body must be exactly the three members", expected, recordedBody.get())
        val names = Regex("\"([a-z_0-9]+)\":").findAll(recordedBody.get().orEmpty()).map { it.groupValues[1] }.toList()
        assertEquals("whisper-server: the member names must be exactly the three", listOf("account_id", "job_id", "sealed_b64"), names)
    }

    @Test
    fun `every status of the intake maps to its answer and every other status is unavailable`() {
        val adapter = HttpSealedHandOff(baseUrl(), key)
        val table = listOf(
            201 to HandOffAnswer.DELIVERED,
            200 to HandOffAnswer.ALREADY_HELD,
            409 to HandOffAnswer.ACCOUNT_FULL,
            404 to HandOffAnswer.NO_ACCOUNT,
            413 to HandOffAnswer.TOO_LARGE,
            400 to HandOffAnswer.BAD_REQUEST,
            403 to HandOffAnswer.BAD_KEY,
            500 to HandOffAnswer.UNAVAILABLE,
            503 to HandOffAnswer.UNAVAILABLE,
            401 to HandOffAnswer.UNAVAILABLE,
            204 to HandOffAnswer.UNAVAILABLE,
            302 to HandOffAnswer.UNAVAILABLE,
        )
        for ((status, expected) in table) {
            scriptedStatus.set(status)
            assertEquals("whisper-server: status $status must answer $expected", expected, send(adapter))
        }
    }

    @Test
    fun `a 503 answer that carries an answer body answers UNAVAILABLE`() {
        scriptedStatus.set(503)
        val answer = send(HttpSealedHandOff(baseUrl(), key))
        assertEquals("whisper-server: a 503 must answer UNAVAILABLE", HandOffAnswer.UNAVAILABLE, answer)
    }

    @Test
    fun `a refused connection is unavailable`() {
        val adapter = HttpSealedHandOff("http://127.0.0.1:${closedPort()}", key)
        assertEquals("whisper-server: a refused connection must answer UNAVAILABLE", HandOffAnswer.UNAVAILABLE, send(adapter))
    }

    @Test
    fun `a server that never answers ends unavailable within the safety net`() {
        blocking.set(true)
        val adapter = HttpSealedHandOff(baseUrl(), key, callTimeout = Duration.ofMillis(400))
        val answer = runBlocking { withTimeout(SAFETY_NET_MS) { adapter.send(sealedCopy()) } }
        assertEquals("whisper-server: a call past the timeout must answer UNAVAILABLE", HandOffAnswer.UNAVAILABLE, answer)
    }

    @Test
    fun `a blank base address or a blank key is refused when the adapter is built and the message holds no key`() {
        val blankAddress = assertThrows(IllegalArgumentException::class.java) { HttpSealedHandOff("", key) }
        val blankKey = assertThrows(IllegalArgumentException::class.java) { HttpSealedHandOff(baseUrl(), "  ") }
        assertTrue("whisper-server: the address refusal must name the module", blankAddress.message.orEmpty().startsWith("whisper-server: "))
        assertTrue("whisper-server: the key refusal must name the module", blankKey.message.orEmpty().startsWith("whisper-server: "))
        assertFalse("whisper-server: the address refusal must not hold the key", blankAddress.message.orEmpty().contains(key))
        assertFalse("whisper-server: the key refusal must not hold the key", blankKey.message.orEmpty().contains(key))
    }

    @Test
    fun `toString of the adapter holds neither the service key nor the userinfo of an address`() {
        val adapter = HttpSealedHandOff("http://user:pass@127.0.0.1:1", key)
        val text = adapter.toString()
        assertFalse("whisper-server: toString must not hold the service key", text.contains(key))
        assertFalse("whisper-server: toString must not hold the userinfo of the address", text.contains("user:pass"))
    }

    @Test
    fun `a cancelled caller ends cancelled within the safety net`() {
        blocking.set(true)
        val adapter = HttpSealedHandOff(baseUrl(), key, callTimeout = Duration.ofSeconds(30))
        runBlocking {
            val call = launch(Dispatchers.Default) {
                adapter.send(sealedCopy())
                returned.set(true)
            }
            withTimeout(SAFETY_NET_MS) { received.await() }
            call.cancel()
            withTimeout(SAFETY_NET_MS) { call.join() }
            assertFalse("whisper-server: a cancelled call must not return an answer", returned.get())
            assertTrue("whisper-server: a cancelled call must end cancelled", call.isCancelled)
        }
    }

    @Test
    fun `a redirect answer is never followed, the target stays unvisited and the answer is UNAVAILABLE`() {
        val adapter = HttpSealedHandOff(baseUrl(), key)
        for (status in listOf(301, 302, 303, 307, 308)) {
            scriptedStatus.set(status)
            redirectLocation.set(baseUrl() + "/redirect-target")
            assertEquals(
                "whisper-server: status $status must answer UNAVAILABLE without following",
                HandOffAnswer.UNAVAILABLE,
                send(adapter),
            )
            assertEquals(
                "whisper-server: status $status must leave the redirect target unvisited",
                0,
                targetHits.get(),
            )
        }
    }

    @Test
    fun `the redirect target is reachable and counts its visits`() {
        val connection = URL(baseUrl() + "/redirect-target").openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        assertEquals("whisper-server: a direct visit must reach the target", 200, connection.responseCode)
        connection.disconnect()
        assertEquals("whisper-server: the target must count the visit", 1, targetHits.get())
    }
}
