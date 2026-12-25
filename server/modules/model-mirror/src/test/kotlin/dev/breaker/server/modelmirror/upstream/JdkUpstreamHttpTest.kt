package dev.breaker.server.modelmirror.upstream

import java.io.IOException
import java.io.InputStream
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class JdkUpstreamHttpTest {
    private val github = FakeGitHub()
    private val http = JdkUpstreamHttp()
    private val url = FakeGitHub.assetUrl(1)
    private val bytes = assetBytes(1000)

    @After
    fun stop() = github.close()

    /** The real client on the loopback address the fake has for [url]. */
    private fun ask(headers: Map<String, String> = emptyMap()): UpstreamAnswer =
        http.get(UpstreamRequest(github.loopback(url), headers, Duration.ofSeconds(15), Duration.ofSeconds(60)))

    @Test
    fun `the limits of the request are on the connection and it follows no redirect`() {
        val request = UpstreamRequest("https://api.github.com/x", mapOf("Accept" to "a/b"), Duration.ofSeconds(3), Duration.ofSeconds(4))

        val connection = http.prepared(request)

        assertEquals(3_000, connection.connectTimeout)
        assertEquals(4_000, connection.readTimeout)
        assertFalse(connection.instanceFollowRedirects)
        assertEquals("a/b", connection.getRequestProperty("Accept"))
    }

    @Test
    fun `a redirect is handed back and not followed`() {
        github.on(url, FakeGitHub.redirect(github.loopback(FakeGitHub.assetUrl(2))))
        github.on(FakeGitHub.assetUrl(2), Reply(200, bytes))

        ask().use { answer ->
            assertEquals(302, answer.status)
            assertEquals(github.loopback(FakeGitHub.assetUrl(2)), answer.headers["location"])
        }
        assertEquals("requests that reached the server", 1, github.received.size)
    }

    @Test
    fun `an error status is an answer with its body`() {
        github.on(url, Reply(500, bytes, mapOf("X-Some-Header" to "yes")))

        ask().use { answer ->
            assertEquals(500, answer.status)
            assertEquals("header names are in lower case", "yes", answer.headers["x-some-header"])
            assertArrayEquals(bytes, answer.body.readAllBytes())
        }
        github.on(url, Reply(404))
        ask().use { assertEquals(0, it.body.readAllBytes().size) }
    }

    @Test
    fun `the declared length is known when there is one`() {
        github.on(url, Reply(200, bytes))
        ask().use { answer ->
            assertEquals(1000L, answer.declaredLength)
            val single = generateSequence { answer.body.read().takeIf { it >= 0 }?.toByte() }.toList()
            assertArrayEquals("read byte by byte", bytes, single.toByteArray())
        }
        github.on(url, Reply(200, bytes, sending = Sending.CHUNKED))
        ask().use {
            assertNull(it.declaredLength)
            assertArrayEquals(bytes, it.body.readAllBytes())
        }
    }

    @Test
    fun `a body that ends before its declared length is no whole body`() {
        github.on(url, Reply(200, bytes, sending = Sending.CUT))

        ask().use { answer -> assertThrows(IOException::class.java) { answer.body.readAllBytes() } }
        ask().use { answer ->
            assertThrows("read byte by byte", IOException::class.java) { while (answer.body.read() >= 0) Unit }
        }
    }

    @Test
    fun `a body that ends early without a word is no whole body either`() {
        fun body(sent: Int): InputStream =
            http.get(UpstreamRequest("$SILENT_END://body/$sent", emptyMap(), Duration.ofSeconds(15), Duration.ofSeconds(60))).body

        assertEquals("all $SILENT_END_DECLARED bytes came", SILENT_END_DECLARED, body(SILENT_END_DECLARED).readAllBytes().size)
        for (sent in listOf(0, SILENT_END_DECLARED - 1)) {
            assertThrows("$sent bytes read at once", IOException::class.java) { body(sent).readAllBytes() }
            val single = body(sent)
            assertThrows("$sent bytes read byte by byte", IOException::class.java) { while (single.read() >= 0) Unit }
        }
    }

    @Test
    fun `no answer is an IOException`() {
        github.on(url, Reply(200, sending = Sending.NO_ANSWER))

        assertThrows(IOException::class.java) { ask() }
    }
}
