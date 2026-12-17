package dev.breaker.server.whisper.http

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** During a token check with a service key, the key and the presented token reach neither stdio nor a
 *  java.util.logging handler on the root logger. A control line logged on a named logger proves the
 *  handler is attached and sees records, so an empty capture cannot pass for a clean one. */
internal class HttpTokenCheckLogLeakTest {

    private val key = "test-key"
    private val token = "tok-abc"

    private class Capture : Handler() {
        val lines = CopyOnWriteArrayList<String>()

        override fun publish(record: LogRecord) {
            lines.add((record.message ?: "") + " " + (record.parameters?.joinToString(" ") ?: ""))
        }

        override fun flush() {}

        override fun close() {}
    }

    @Test(timeout = 20_000)
    fun `the service key and the presented token never reach stdio or a root log handler`() {
        val capture = Capture()
        val root = Logger.getLogger("")
        val outCapture = ByteArrayOutputStream()
        val errCapture = ByteArrayOutputStream()
        val oldOut = System.out
        val oldErr = System.err
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/internal/v1/token/use") { exchange ->
            val body = "{\"account_id\":7,\"kind\":\"session\",\"role\":\"user\"}".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        root.addHandler(capture)
        System.setOut(PrintStream(outCapture, true))
        System.setErr(PrintStream(errCapture, true))
        var refusedAnswer: TokenAnswer? = null
        var liveAnswer: TokenAnswer? = null
        try {
            Logger.getLogger("whisper.probe").warning("probe-line")
            val refusedPort = ServerSocket(0).use { it.localPort }
            refusedAnswer = runBlocking {
                HttpTokenCheck("http://127.0.0.1:$refusedPort", key).use(token)
            }
            liveAnswer = runBlocking {
                HttpTokenCheck("http://127.0.0.1:${server.address.port}", key).use(token)
            }
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
            root.removeHandler(capture)
            server.stop(0)
        }
        val handled = capture.lines.joinToString("\n")
        assertTrue("the capture is live: the probe line reached the root handler", handled.contains("probe-line"))
        assertFalse("the service key must not reach a root log handler", handled.contains(key))
        assertFalse("the presented token must not reach a root log handler", handled.contains(token))
        val out = outCapture.toString()
        val err = errCapture.toString()
        assertFalse("the service key must not reach stdio", out.contains(key) || err.contains(key))
        assertFalse("the presented token must not reach stdio", out.contains(token) || err.contains(token))
        assertEquals("the refused check answers Unavailable", TokenAnswer.Unavailable, refusedAnswer)
        assertEquals("the live check reads account 7 as a session token", TokenAnswer.Live(7L, "session"), liveAnswer)
    }
}
