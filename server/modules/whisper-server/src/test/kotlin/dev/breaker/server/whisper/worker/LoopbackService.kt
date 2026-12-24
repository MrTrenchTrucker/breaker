package dev.breaker.server.whisper.worker

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One request as a [LoopbackService] got it. */
internal class SeenRequest(val method: String, val path: String, val headers: Map<String, List<String>>, val body: String) {
    /** The first value of the header [name], or null; [name] is written as the JDK server writes it (Xxx-yyy). */
    fun header(name: String): String? = headers[name]?.firstOrNull()

    /** Everything the caller sent as one text, for a search that must find nothing. */
    fun everything(): String = "$method $path $headers $body"
}

/** What a [LoopbackService] answers. The latches hold the answer back before or after its headers. */
internal class LoopbackAnswer(
    val status: Int,
    val body: String = "",
    val headers: Map<String, String> = mapOf("Content-Type" to "application/json"),
    val holdBefore: CountDownLatch? = null,
    val holdBody: CountDownLatch? = null,
)

/** An HTTP server on loopback that records each request. [answer] can be replaced while it runs. */
internal class LoopbackService(@Volatile var answer: (SeenRequest) -> LoopbackAnswer) : Closeable {
    val requests = CopyOnWriteArrayList<SeenRequest>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val port: Int get() = server.address.port
    val baseUrl: String get() = "http://127.0.0.1:$port"

    init {
        server.createContext("/") { exchange -> serve(exchange) }
        server.start()
    }

    fun paths(): List<String> = requests.map { it.path }

    private fun serve(exchange: HttpExchange) {
        try {
            val sent = String(exchange.requestBody.readBytes(), Charsets.ISO_8859_1)
            val seen = SeenRequest(exchange.requestMethod, exchange.requestURI.path, exchange.requestHeaders.toMap(), sent)
            requests.add(seen)
            val given = answer(seen)
            given.holdBefore?.await(HOLD_SECONDS, TimeUnit.SECONDS)
            given.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val bytes = given.body.toByteArray(Charsets.UTF_8)
            // Length 0 means chunked here, so the headers can go out before a body that is held back.
            exchange.sendResponseHeaders(given.status, if (given.holdBody == null && bytes.isEmpty()) -1L else 0L)
            if (given.holdBody != null) {
                exchange.responseBody.flush()
                given.holdBody.await(HOLD_SECONDS, TimeUnit.SECONDS)
            }
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        } catch (gone: IOException) {
            // The caller has given up on this request and closed the connection.
        } finally {
            exchange.close()
        }
    }

    override fun close() {
        server.stop(0)
    }

    companion object {
        private const val HOLD_SECONDS: Long = 20L

        /** A speech service that hears [text] in every upload and is healthy. */
        fun speech(text: String): LoopbackService = LoopbackService { LoopbackAnswer(200, "{\"text\":\"$text\"}") }
    }
}
