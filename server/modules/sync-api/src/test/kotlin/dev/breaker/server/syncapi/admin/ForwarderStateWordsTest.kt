package dev.breaker.server.syncapi.admin

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words switched_off and setting_unknown of the forwarder check, and the time the check is given. */
internal class ForwarderStateWordsTest {

    @Test
    fun `a 200 answer with the word switched_off or setting_unknown gives that state`() {
        assertEquals(ForwarderState.SWITCHED_OFF, forwarderStateOf(200, """{"forwarder":"switched_off"}"""))
        assertEquals(ForwarderState.SETTING_UNKNOWN, forwarderStateOf(200, """{"forwarder":"setting_unknown"}"""))
    }

    @Test
    fun `another status or a longer body with these words is not reachable`() {
        for (word in listOf("switched_off", "setting_unknown")) {
            assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(503, """{"forwarder":"$word"}"""))
            assertEquals(ForwarderState.NOT_REACHABLE, forwarderStateOf(200, """{"forwarder":"$word","x":1}"""))
        }
    }

    @Test
    fun `the test answer names both words`() {
        assertEquals("""{"reachable":false,"state":"switched_off"}""", testServiceBody(ForwarderState.SWITCHED_OFF))
        assertEquals("""{"reachable":false,"state":"setting_unknown"}""", testServiceBody(ForwarderState.SETTING_UNKNOWN))
    }

    // whisper-server may take 6 seconds of its own, so an answer after 4.5 seconds is a good answer.
    @Test(timeout = 30_000)
    fun `an answer that takes four and a half seconds is read`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health/forwarder") { exchange ->
            Thread.sleep(4_500L)
            val body = """{"forwarder":"reachable"}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val state = runBlocking { probeForwarder("http://127.0.0.1:${server.address.port}/health/forwarder") }
            assertEquals("sync-api: a slow good answer", ForwarderState.REACHABLE, state)
        } finally {
            server.stop(0)
        }
    }

    // A source pin: the upper end of the time. Gradle runs tests with the module folder as the working directory.
    @Test
    fun `the whole check is given eight seconds and one to connect`() {
        val file = File("src/main/kotlin/dev/breaker/server/syncapi/admin/ForwarderState.kt")
        assertTrue("sync-api: the source file must exist: ${file.absolutePath}", file.isFile)
        val source = file.readText()
        assertEquals("sync-api: the request timeout", 1, Regex("""\.timeout\(Duration\.ofSeconds\(8\)\)""").findAll(source).count())
        assertEquals("sync-api: the connect timeout", 1, Regex("""\.connectTimeout\(Duration\.ofSeconds\(1\)\)""").findAll(source).count())
    }
}
