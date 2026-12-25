package dev.breaker.server.modelmirror.upstream

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.breaker.server.modelmirror.MirrorFailure
import dev.breaker.server.modelmirror.MirrorReason
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert

/** How [FakeGitHub] sends the body of a [Reply]. */
internal enum class Sending {
    /** The answer declares its length and holds that many bytes. */
    DECLARED,

    /** The answer declares no length. */
    CHUNKED,

    /** The answer declares its length and the connection ends after half of it. */
    CUT,

    /** The connection ends without any answer. */
    NO_ANSWER,
}

/**
 * One answer of [FakeGitHub]. [midBody] runs after the first half of the body was sent and before the second half is,
 * on the thread of the server: the caller cannot be done with the body while it runs, so no clock is needed to look at
 * something "while the body streams". It must not throw, and what it saw belongs in something safe between threads.
 */
internal class Reply(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val headers: Map<String, String> = emptyMap(),
    val sending: Sending = Sending.DECLARED,
    val midBody: () -> Unit = {},
)

/**
 * GitHub on the loopback address. The caller asks the real https addresses, after its own rules for them; this swaps
 * only scheme, host and port and hands the request to the real client. An address nobody scripted is an AssertionError.
 */
internal class FakeGitHub : UpstreamHttp, Closeable {
    private val client = JdkUpstreamHttp()
    private val replies = ConcurrentHashMap<String, Reply>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    /** Every request as the caller made it, in order. */
    val asked = CopyOnWriteArrayList<UpstreamRequest>()

    /** The headers of every request as they came over the wire, names in lower case. */
    val received = CopyOnWriteArrayList<Map<String, String>>()

    /** The addresses that were asked, in order. */
    val urls: List<String> get() = asked.map { it.url }

    init {
        server.createContext("/") { exchange -> answer(exchange) }
        server.start()
    }

    /** From now on a request for [url] gets [reply]. */
    fun on(url: String, reply: Reply) {
        replies[url] = reply
    }

    override fun get(request: UpstreamRequest): UpstreamAnswer {
        asked.add(request)
        if (!replies.containsKey(request.url)) throw AssertionError("nobody scripted an answer for ${request.url}")
        return client.get(request.copy(url = loopback(request.url)))
    }

    /** Where the request for the https address [url] really goes: the host becomes the first part of the path. */
    fun loopback(url: String): String {
        if (!url.startsWith(HTTPS)) throw AssertionError("not an https address: $url")
        return "http://127.0.0.1:${server.address.port}/" + url.removePrefix(HTTPS)
    }

    override fun close() = server.stop(0)

    private fun answer(exchange: HttpExchange) {
        try {
            received.add(exchange.requestHeaders.entries.associate { (name, values) -> name.lowercase() to values.joinToString() })
            val reply = replies[HTTPS + exchange.requestURI.toString().removePrefix("/")] ?: return
            if (reply.sending != Sending.NO_ANSWER) send(exchange, reply)
        } catch (_: IOException) {
            // The caller closed the connection before the end of the body.
        } finally {
            exchange.close()
        }
    }

    private fun send(exchange: HttpExchange, reply: Reply) {
        val size = reply.body.size
        reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        // The JDK server reads 0 as "no declared length" and -1 as "no body".
        val length = if (reply.sending == Sending.CHUNKED) 0L else if (size == 0) -1L else size.toLong()
        exchange.sendResponseHeaders(reply.status, length)
        if (length == -1L) return
        val out = exchange.responseBody
        out.write(reply.body, 0, size / 2)
        out.flush()
        reply.midBody()
        if (reply.sending == Sending.CUT) return
        out.write(reply.body, size / 2, size - size / 2)
        out.close()
    }

    companion object {
        private const val HTTPS = "https://"

        /** The signed part of the address a download is sent on to. It must never be seen in a text. */
        const val SIGNATURE = "sig=SIGNEDSECRET"

        /** The address of the download route of asset [id]. */
        fun assetUrl(id: Long): String = "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/$id"

        /** The signed address the download route of asset [id] sends the caller on to. */
        fun signedUrl(id: Long): String =
            "https://release-assets.githubusercontent.com/github-production-release-asset/1/$id?sp=r&$SIGNATURE"

        fun tagUrl(release: String): String =
            "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/$release"

        fun pageUrl(releaseId: Long, page: Int): String =
            "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/$releaseId/assets?per_page=100&page=$page"

        fun json(text: String, status: Int = 200): Reply =
            Reply(status, text.toByteArray(), mapOf("Content-Type" to "application/json; charset=utf-8"))

        fun redirect(to: String, status: Int = 302): Reply = Reply(status, headers = mapOf("Location" to to))

        /** One item of an asset page. [digest] is the text after `sha256:`, or null for an asset without one. */
        fun assetJson(
            id: Long,
            name: String,
            size: Long,
            digest: String? = null,
            updatedAt: String = "2026-12-24T15:10:48Z",
            state: String = "uploaded",
        ): String {
            val quoted = if (digest == null) "null" else "\"sha256:$digest\""
            return """{"id":$id,"name":"$name","uploader":{"id":1},"state":"$state","size":$size,"digest":$quoted,"updated_at":"$updatedAt"}"""
        }
    }
}

/** Scripts [release] with the asset items [items], cut into pages of 100 as GitHub does. */
internal fun FakeGitHub.release(release: String, releaseId: Long, items: List<String>) {
    on(FakeGitHub.tagUrl(release), FakeGitHub.json("""{"id":$releaseId,"tag_name":"$release","assets":[]}"""))
    val pages = items.chunked(100).toMutableList()
    // A full last page is followed by an empty one.
    if (items.size % 100 == 0) pages.add(emptyList())
    pages.forEachIndexed { index, page ->
        on(FakeGitHub.pageUrl(releaseId, index + 1), FakeGitHub.json(page.joinToString(",", "[", "]")))
    }
}

/** Scripts the download of asset [id]: the API sends the caller on to the signed address, and that answers [reply]. */
internal fun FakeGitHub.download(id: Long, reply: Reply) {
    on(FakeGitHub.assetUrl(id), FakeGitHub.redirect(FakeGitHub.signedUrl(id)))
    on(FakeGitHub.signedUrl(id), reply)
}

/** The text of the test resource [name] under `upstream/`. */
internal fun upstreamFixture(name: String): String =
    FakeGitHub::class.java.getResource("/upstream/$name")?.readText() ?: throw AssertionError("no fixture $name")

/** Runs [block], which must refuse with exactly [reason]; [what] names the case. */
internal fun assertFails(what: String, reason: MirrorReason, block: () -> Unit): MirrorFailure {
    val failure = Assert.assertThrows("$what must be refused", MirrorFailure::class.java) { block() }
    Assert.assertEquals("the reason for $what", reason, failure.reason)
    return failure
}
