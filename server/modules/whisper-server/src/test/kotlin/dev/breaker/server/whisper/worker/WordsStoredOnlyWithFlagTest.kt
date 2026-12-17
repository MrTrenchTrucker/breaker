package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The stored result gains a words member only when the word timestamp flag is on and the reply
// carried at least one word. With the flag off, a reply that carries words must store the same
// bytes as the same reply without words: the module card states that rule.
internal class WordsStoredOnlyWithFlagTest {

    private lateinit var server: HttpServer
    private var responseBody: String = ""

    private val replyWithWords =
        """{"text":"hello world","segments":[{"start":0.0,"end":1.0,"text":"hello world"}],""" +
            """"words":[{"word":"hello","start":0.0,"end":0.5},{"word":"world","start":0.5,"end":1.0}]}"""

    private val replyWithoutWords =
        """{"text":"hello world","segments":[{"start":0.0,"end":1.0,"text":"hello world"}]}"""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/audio/transcriptions") { exchange ->
            exchange.requestBody.readBytes()
            val bytes = responseBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun storedResult(wordTimestamps: Boolean, reply: String): String {
        responseBody = reply
        val forwarder = HttpTranscriptionForwarder(
            DownstreamConfig(
                baseUrl = "http://127.0.0.1:${server.address.port}",
                wordTimestamps = wordTimestamps,
                requestTimeout = Duration.ofSeconds(5),
            )
        )
        val outcome = runBlocking {
            withTimeout(30_000L) { forwarder.forward(ForwardRequest(1L, byteArrayOf(1, 2, 3), 1)) }
        }
        assertTrue("whisper-server: expected Success but was $outcome", outcome is ForwardOutcome.Success)
        return (outcome as ForwardOutcome.Success).result
    }

    @Test
    fun `flag off with words in the reply stores the same bytes as the same reply without words`() {
        val withWords = storedResult(wordTimestamps = false, reply = replyWithWords)
        val withoutWords = storedResult(wordTimestamps = false, reply = replyWithoutWords)
        assertFalse(
            "whisper-server: with the flag off the stored result must not carry a words member",
            withWords.contains("\"words\""),
        )
        assertEquals(
            "whisper-server: with the flag off the stored result must equal the result of the reply without words",
            withoutWords,
            withWords,
        )
        assertEquals(
            "whisper-server: with the flag off the stored result must be the text, segments and language only",
            "{\"text\":\"hello world\",\"segments\":[{\"start\":0.0,\"end\":1.0,\"text\":\"hello world\"}],\"language\":\"\"}",
            withWords,
        )
    }

    @Test
    fun `flag on with words in the reply keeps the words member after segments`() {
        val result = storedResult(wordTimestamps = true, reply = replyWithWords)
        assertEquals(
            "whisper-server: with the flag on the stored result must keep the words member after segments",
            "{\"text\":\"hello world\",\"segments\":[{\"start\":0.0,\"end\":1.0,\"text\":\"hello world\"}]," +
                "\"words\":[{\"word\":\"hello\",\"start\":0.0,\"end\":0.5},{\"word\":\"world\",\"start\":0.5,\"end\":1.0}]," +
                "\"language\":\"\"}",
            result,
        )
    }

    @Test
    fun `flag on with a reply without words stores the result with no words member`() {
        val result = storedResult(wordTimestamps = true, reply = replyWithoutWords)
        assertFalse(
            "whisper-server: with the flag on and no word in the reply the stored result must not mention words",
            result.contains("\"words\""),
        )
        assertEquals(
            "whisper-server: with the flag on and no word in the reply the stored result must be the text, segments and language",
            "{\"text\":\"hello world\",\"segments\":[{\"start\":0.0,\"end\":1.0,\"text\":\"hello world\"}],\"language\":\"\"}",
            result,
        )
    }
}
