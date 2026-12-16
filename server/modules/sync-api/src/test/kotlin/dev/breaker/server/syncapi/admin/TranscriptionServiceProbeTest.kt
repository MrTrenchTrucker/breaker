package dev.breaker.server.syncapi.admin

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The safety rules of [probeServiceBaseUrl], played against loopback listeners and fake resolvers. */
internal class TranscriptionServiceProbeTest {

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
        const val CONNECT_MS = 300
        const val TOTAL_MS = 800
        const val MAX_HEAD_BYTES = 16_384
        const val CRLF_CRLF = 0x0D0A0D0A
        val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")
        val LOOPBACK_2: InetAddress = InetAddress.getByName("127.0.0.2")
    }

    private val closeables = CopyOnWriteArrayList<AutoCloseable>()

    @After
    fun closeEverything() {
        for (item in closeables) {
            try {
                item.close()
            } catch (e: Exception) {
                // Closed earlier by the test or by the probe.
            }
        }
        closeables.clear()
    }

    /** A loopback listener. Each accepted socket is handed to [responder] on a daemon thread. */
    private class LoopbackServer(
        bind: InetAddress,
        port: Int,
        private val responder: (Socket, LoopbackServer) -> Unit,
    ) : AutoCloseable {
        private val listener = ServerSocket(port, 5, bind)
        val port: Int = listener.localPort
        private val accepted = CopyOnWriteArrayList<Socket>()
        private val connectionCount = AtomicInteger(0)
        private val heads = CopyOnWriteArrayList<String>()
        private val acceptedSignal = CountDownLatch(1)

        @Volatile
        private var closed = false

        init {
            Thread(Runnable { acceptLoop() }, "sync-api-probe-test-accept").apply {
                isDaemon = true
                start()
            }
        }

        val connections: Int
            get() = connectionCount.get()

        val requestHeads: List<String>
            get() = heads.toList()

        fun record(head: String) {
            heads.add(head)
        }

        fun awaitConnection(timeoutMs: Long): Boolean = acceptedSignal.await(timeoutMs, TimeUnit.MILLISECONDS)

        private fun acceptLoop() {
            while (!closed) {
                val socket = try {
                    listener.accept()
                } catch (e: Exception) {
                    return
                }
                accepted.add(socket)
                connectionCount.incrementAndGet()
                acceptedSignal.countDown()
                Thread(Runnable { serve(socket) }, "sync-api-probe-test-connection").apply {
                    isDaemon = true
                    start()
                }
            }
        }

        private fun serve(socket: Socket) {
            try {
                responder(socket, this)
            } catch (e: Exception) {
                // The probe closed its side early: the write fails and the connection ends here.
            } finally {
                try {
                    socket.close()
                } catch (e: Exception) {
                    // Closed earlier.
                }
            }
        }

        override fun close() {
            closed = true
            try {
                listener.close()
            } catch (e: Exception) {
                // Closed earlier.
            }
            for (socket in accepted) {
                try {
                    socket.close()
                } catch (e: Exception) {
                    // Closed earlier.
                }
            }
        }
    }

    /** Answers each name with the next entry of [script]; records every name it is asked for. */
    private class FakeResolver(private val script: (Int) -> List<InetAddress>) : HostResolver {
        val hosts: MutableList<String> = CopyOnWriteArrayList<String>()

        override fun resolve(host: String): List<InetAddress> {
            hosts.add(host)
            return script(hosts.size - 1)
        }
    }

    /** Blocks for [blockMs] on every lookup, then answers loopback; records every name it is asked for. */
    private class SlowResolver(private val blockMs: Long) : HostResolver {
        val hosts: MutableList<String> = CopyOnWriteArrayList<String>()

        override fun resolve(host: String): List<InetAddress> {
            hosts.add(host)
            Thread.sleep(blockMs)
            return listOf(LOOPBACK)
        }
    }

    private fun newServer(
        bind: InetAddress = LOOPBACK,
        port: Int = 0,
        responder: (Socket, LoopbackServer) -> Unit,
    ): LoopbackServer {
        val server = LoopbackServer(bind, port, responder)
        closeables.add(server)
        return server
    }

    private fun Socket.readHead(): String {
        val input = getInputStream()
        val bytes = ByteArrayOutputStream()
        var tail = 0
        while (bytes.size() < MAX_HEAD_BYTES) {
            val b = input.read()
            if (b < 0) break
            bytes.write(b)
            tail = (tail shl 8) or b
            if (tail == CRLF_CRLF) break
        }
        return String(bytes.toByteArray(), Charsets.US_ASCII)
    }

    private fun Socket.awaitPeerClose(): Boolean {
        return try {
            val input = getInputStream()
            var b = input.read()
            while (b >= 0) {
                b = input.read()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun answer(socket: Socket, statusLine: String, extraHeader: String = "") {
        val head = "$statusLine\r\n${extraHeader}Content-Length: 0\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(head.toByteArray(Charsets.US_ASCII))
    }

    private fun url(host: String, port: Int, path: String = ""): String = "http://$host:$port$path"

    private fun literal(text: String): InetAddress = InetAddress.getByName(text)

    private fun mappedBytes(a: Int, b: Int, c: Int, d: Int): InetAddress {
        val raw = ByteArray(16)
        raw[10] = 0xFF.toByte()
        raw[11] = 0xFF.toByte()
        raw[12] = a.toByte()
        raw[13] = b.toByte()
        raw[14] = c.toByte()
        raw[15] = d.toByte()
        return InetAddress.getByAddress(raw)
    }

    private fun ipv6LoopbackUsable(): Boolean = try {
        ServerSocket(0, 1, literal("::1")).use { true }
    } catch (e: Exception) {
        false
    }

    private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000

    private fun headerValue(lines: List<String>, name: String): String? =
        lines.firstOrNull { it.substringBefore(':').trim().equals(name, ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()

    /** Fills the accept queue of a listener that never accepts, so the next connect cannot complete. */
    private fun fillAcceptQueue(port: Int): Boolean {
        repeat(8) {
            val socket = Socket()
            closeables.add(socket)
            try {
                socket.connect(InetSocketAddress(LOOPBACK, port), 200)
            } catch (e: SocketTimeoutException) {
                return true
            }
        }
        return false
    }

    /** The loopback listener is listed first and the refused address second: the probe must refuse the name. */
    private suspend fun assertRefusedBehindLoopback(label: String, refused: InetAddress) {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK, refused) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertFalse("sync-api: $label is refused, even with loopback listed first", result)
        assertEquals("sync-api: $label: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: $label: no connection is made", 0, server.connections)
    }

    // ---------- URL text and literal hosts (the validator runs before any resolution) ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a URL text the validator refuses is answered false with no resolution and no connection`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val port = server.port
        val texts = listOf(
            "ftp://whisper-server:$port/",
            "http://user:secret@whisper-server:$port/",
            "http://whisper-server:$port/?k=v",
            "http://whisper-server:$port/#x",
            "http://whisper-server.:$port/",
            "http://whisper server:$port/",
            " http://whisper-server:$port/",
            "http://[::1:$port/",
            "http://whisper-server:0/",
            "http://whisper-server:65536/",
        )
        for (text in texts) {
            val resolver = FakeResolver { listOf(LOOPBACK) }
            val result = probeServiceBaseUrl(text, resolver)
            assertFalse("sync-api: refused text is answered false: $text", result)
            assertEquals("sync-api: refused text is not resolved: $text", 0, resolver.hosts.size)
        }
        assertEquals("sync-api: refused texts make no connection", 0, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a URL whose literal host is a refused address is answered false before any resolution`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        for (host in listOf("169.254.169.254", "0.0.0.0", "[fe80::1]", "[::ffff:169.254.1.1]", "[::]")) {
            val resolver = FakeResolver { listOf(LOOPBACK) }
            val result = probeServiceBaseUrl(url(host, server.port), resolver)
            assertFalse("sync-api: literal $host is refused", result)
            assertEquals("sync-api: literal $host is not resolved", 0, resolver.hosts.size)
        }
        assertEquals("sync-api: refused literals make no connection", 0, server.connections)
    }

    // ---------- resolution: once for a name, never for a literal ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a name host is resolved exactly once and the answer is used for the connection`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertTrue("sync-api: the resolved loopback address answers 200", result)
        assertEquals("sync-api: the name is resolved once", listOf("whisper-server"), resolver.hosts)
        assertEquals("sync-api: one connection", 1, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `an IPv4 literal host is connected without any resolution`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl(url("127.0.0.1", server.port), resolver)
        assertTrue("sync-api: the IPv4 literal answers 200", result)
        assertEquals("sync-api: an IPv4 literal is not resolved", 0, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a bracketed IPv6 literal host is connected without any resolution`() = runBlocking<Unit> {
        assumeTrue("sync-api: this host has an IPv6 loopback", ipv6LoopbackUsable())
        val server = newServer(bind = literal("::1")) { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl("http://[::1]:${server.port}/", resolver)
        assertTrue("sync-api: the IPv6 literal answers 200", result)
        assertEquals("sync-api: an IPv6 literal is not resolved", 0, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `an upper-case scheme is probed like a lower-case one`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl("HTTP://whisper-server:${server.port}/", resolver)
        assertTrue("sync-api: an upper-case scheme answers 200", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    // ---------- refused addresses in the resolved list ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `refused IPv4 link-local and zero-network addresses are refused even when loopback is also resolved`() = runBlocking<Unit> {
        for (text in listOf("169.254.0.0", "169.254.169.254", "169.254.255.255", "0.0.0.0", "0.255.255.255")) {
            assertRefusedBehindLoopback(text, literal(text))
        }
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `refused IPv6 link-local and unspecified addresses are refused even when loopback is also resolved`() = runBlocking<Unit> {
        for (text in listOf("fe80::1", "febf:ffff::1", "::")) {
            assertRefusedBehindLoopback(text, literal(text))
        }
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `refused IPv4-mapped addresses written as literals are refused`() = runBlocking<Unit> {
        assertRefusedBehindLoopback("::ffff:169.254.169.254", literal("::ffff:169.254.169.254"))
        assertRefusedBehindLoopback("::ffff:0.0.0.1", literal("::ffff:0.0.0.1"))
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `refused IPv4-mapped addresses written as 16-byte arrays are refused`() = runBlocking<Unit> {
        val linkLocal = mappedBytes(169, 254, 169, 254)
        val zeroNetwork = mappedBytes(0, 1, 2, 3)
        assertEquals("sync-api: the 16-byte array is read as the IPv4 address", "169.254.169.254", linkLocal.hostAddress)
        assertEquals("sync-api: the 16-byte array is read as the IPv4 address", "0.1.2.3", zeroNetwork.hostAddress)
        assertRefusedBehindLoopback("169.254.169.254 as mapped bytes", linkLocal)
        assertRefusedBehindLoopback("0.1.2.3 as mapped bytes", zeroNetwork)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `refused IPv4-compatible and NAT64 addresses are refused`() = runBlocking<Unit> {
        for (text in listOf("::169.254.169.254", "::0.0.0.2", "64:ff9b::a9fe:a9fe", "64:ff9b::0.0.0.1")) {
            assertRefusedBehindLoopback(text, literal(text))
        }
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a name that resolves to both loopback addresses is probed`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(literal("127.0.0.1"), literal("::1")) }
        val result = probeServiceBaseUrl(url("localhost", server.port), resolver)
        assertTrue("sync-api: a name resolving to 127.0.0.1 and ::1 answers 200", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: one connection", 1, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `the loopback address in IPv4-mapped form is allowed`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(literal("::ffff:127.0.0.1")) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertTrue("sync-api: the mapped loopback address answers 200", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: one connection", 1, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `an empty resolution is answered false with no connection and no fallback lookup of the name`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { emptyList<InetAddress>() }
        val result = probeServiceBaseUrl(url("localhost", server.port), resolver)
        assertFalse("sync-api: an empty resolution is answered false", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: no connection is made", 0, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a resolver that throws is answered false with no connection and no fallback lookup of the name`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { throw IllegalStateException("sync-api: the resolver failed") }
        val result = probeServiceBaseUrl(url("localhost", server.port), resolver)
        assertFalse("sync-api: a throwing resolver is answered false", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: no connection is made", 0, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `the probe connects to the address it checked and resolves the name only once`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { call -> if (call == 0) listOf(LOOPBACK) else listOf(literal("169.254.169.254")) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertTrue("sync-api: the address that was checked is the one reached", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: one connection, to the checked address", 1, server.connections)
    }

    // ---------- no fallback across resolved addresses ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a name that resolves to two addresses is connected at the first address only, never at the second`() = runBlocking<Unit> {
        val first = newServer { socket, srv ->
            srv.record(socket.readHead())
        }
        val second = newServer(bind = LOOPBACK_2, port = first.port) { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK, LOOPBACK_2) }
        val result = probeServiceBaseUrl(url("whisper-server", first.port), resolver)
        assertFalse("sync-api: the first address closes without an answer, so the probe answers false", result)
        assertEquals("sync-api: the second address gets no connection (no fallback)", 0, second.connections)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `the first resolved address is the one used when it answers`() = runBlocking<Unit> {
        val first = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val second = newServer(bind = LOOPBACK_2, port = first.port) { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK, LOOPBACK_2) }
        val result = probeServiceBaseUrl(url("whisper-server", first.port), resolver)
        assertTrue("sync-api: the first address answers 200", result)
        assertEquals("sync-api: the first address gets the connection", 1, first.connections)
        assertEquals("sync-api: the second address gets no connection", 0, second.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a refused address listed first is refused even when a loopback address follows it`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(literal("0.0.0.0"), LOOPBACK) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertFalse("sync-api: a refused address first makes the answer false", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        assertEquals("sync-api: no connection is made", 0, server.connections)
    }

    // ---------- request shape ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `the request line and header names are exactly the four the probe sends`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port, "/api/v1/"), resolver)
        assertTrue("sync-api: the answer is 200", result)
        assertEquals("sync-api: one connection", 1, server.connections)
        val lines = (server.requestHeads.firstOrNull() ?: "").split("\r\n").filter { it.isNotEmpty() }
        assertEquals("sync-api: the request line keeps the trailing slash", "GET /api/v1/ HTTP/1.1", lines.firstOrNull())
        val headers = lines.drop(1)
        assertEquals("sync-api: four header lines", 4, headers.size)
        assertEquals(
            "sync-api: header names are Host, Connection, Accept and User-Agent only",
            setOf("host", "connection", "accept", "user-agent"),
            headers.map { it.substringBefore(':').trim().lowercase() }.toSet(),
        )
        assertEquals("sync-api: Host carries the port", "whisper-server:${server.port}", headerValue(headers, "Host"))
        assertEquals("sync-api: Connection is close", "close", headerValue(headers, "Connection"))
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a URL without a path is requested as slash`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertTrue("sync-api: the answer is 200", result)
        val lines = (server.requestHeads.firstOrNull() ?: "").split("\r\n").filter { it.isNotEmpty() }
        assertEquals("sync-api: the request line is GET slash", "GET / HTTP/1.1", lines.firstOrNull())
        assertEquals("sync-api: Host carries the port", "whisper-server:${server.port}", headerValue(lines.drop(1), "Host"))
    }

    // ---------- status line ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `every HTTP status line answer counts as reachable`() = runBlocking<Unit> {
        for (code in listOf(200, 204, 301, 302, 401, 404, 500, 503)) {
            val server = newServer { socket, srv ->
                srv.record(socket.readHead())
                answer(socket, "HTTP/1.1 $code Status")
            }
            val resolver = FakeResolver { listOf(LOOPBACK) }
            val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
            assertTrue("sync-api: HTTP $code counts as reachable", result)
            assertEquals("sync-api: HTTP $code: the name is resolved once", 1, resolver.hosts.size)
        }
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `an HTTP slash 1 point 0 status line counts as reachable`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.0 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        assertTrue("sync-api: an HTTP/1.0 status line answers 200", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a redirect is not followed and its target gets no connection`() = runBlocking<Unit> {
        val target = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val first = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 302 Found", "Location: http://127.0.0.1:${target.port}/moved\r\n")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl(url("whisper-server", first.port), resolver)
        assertTrue("sync-api: a 302 is the completed answer", result)
        assertEquals("sync-api: the redirect target gets zero connections", 0, target.connections)
        assertEquals("sync-api: the first address gets one connection", 1, first.connections)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `text that is not an HTTP 1 point x status line, or an answer cut off before its status line ends, is refused`() = runBlocking<Unit> {
        val payloads = listOf(
            "",
            "XHTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n",
            "HTTP/2 200\r\n\r\n",
            "hello 200\r\n\r\n",
            "HTTP/1.1 200 OK",
            "HTTP/1.1 20",
        )
        for ((index, payload) in payloads.withIndex()) {
            val server = newServer { socket, srv ->
                srv.record(socket.readHead())
                socket.getOutputStream().write(payload.toByteArray(Charsets.US_ASCII))
            }
            val resolver = FakeResolver { listOf(LOOPBACK) }
            val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
            assertFalse("sync-api: payload $index is refused", result)
            assertEquals("sync-api: payload $index: the name is resolved once", 1, resolver.hosts.size)
        }
    }

    // ---------- body and timing ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `an endless body after the status line does not hold the answer`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Length: 1000000000\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            val chunk = ByteArray(16_384) { 'x'.code.toByte() }
            while (true) {
                out.write(chunk)
                out.flush()
            }
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        val elapsed = elapsedMs(started)
        assertTrue("sync-api: the status line answers, the body does not", result)
        assertTrue("sync-api: answered within 1500 ms, took $elapsed ms", elapsed < 1_500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a 50 MB body sent in one burst does not hold the answer`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Length: 52428800\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            val chunk = ByteArray(1_048_576)
            repeat(50) { out.write(chunk) }
            out.flush()
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver)
        val elapsed = elapsedMs(started)
        assertTrue("sync-api: the status line answers 200", result)
        assertTrue("sync-api: answered within 1500 ms, took $elapsed ms", elapsed < 1_500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a server that accepts and never answers is given up on within the total timeout`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            socket.awaitPeerClose()
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver, CONNECT_MS, TOTAL_MS)
        val elapsed = elapsedMs(started)
        assertFalse("sync-api: a silent server is down", result)
        assertTrue("sync-api: given up within ${TOTAL_MS + 500} ms, took $elapsed ms", elapsed < TOTAL_MS + 500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a slow drip that never completes the status line is given up on within the total timeout`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            val out = socket.getOutputStream()
            while (true) {
                out.write('H'.code)
                out.flush()
                Thread.sleep(300)
            }
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver, CONNECT_MS, TOTAL_MS)
        val elapsed = elapsedMs(started)
        assertFalse("sync-api: a drip that never ends its status line is down", result)
        assertTrue("sync-api: given up within ${TOTAL_MS + 500} ms, took $elapsed ms", elapsed < TOTAL_MS + 500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a connect to a closed loopback port is answered false within the connect timeout`() = runBlocking<Unit> {
        val closedPort = ServerSocket(0, 1, LOOPBACK).use { it.localPort }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", closedPort), resolver, CONNECT_MS, TOTAL_MS)
        val elapsed = elapsedMs(started)
        assertFalse("sync-api: a closed port is down", result)
        assertTrue("sync-api: given up within ${CONNECT_MS + 500} ms, took $elapsed ms", elapsed < CONNECT_MS + 500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a connect that cannot complete is given up on within the connect timeout`() = runBlocking<Unit> {
        val listener = ServerSocket(0, 1, LOOPBACK)
        closeables.add(listener)
        assumeTrue("sync-api: the accept queue of this loopback listener can be filled", fillAcceptQueue(listener.localPort))
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", listener.localPort), resolver, CONNECT_MS, TOTAL_MS)
        val elapsed = elapsedMs(started)
        assertFalse("sync-api: a connect that never completes is down", result)
        assertTrue("sync-api: given up within ${CONNECT_MS + 500} ms, took $elapsed ms", elapsed < CONNECT_MS + 500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    // ---------- cancellation ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a cancelled probe rethrows CancellationException and the server sees the connection close`() = runBlocking<Unit> {
        val peerClosed = CountDownLatch(1)
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            if (socket.awaitPeerClose()) peerClosed.countDown()
        }
        val outcome = CompletableDeferred<Any>()
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val job = launch(Dispatchers.Default) {
            val thrown: Any = try {
                probeServiceBaseUrl(url("whisper-server", server.port), resolver, CONNECT_MS, TOTAL_MS)
            } catch (e: CancellationException) {
                e
            }
            outcome.complete(thrown)
        }
        assertTrue("sync-api: the probe connects before it is cancelled", server.awaitConnection(2_000))
        job.cancel()
        val result = outcome.await()
        assertTrue("sync-api: the cancellation is rethrown, got $result", result is CancellationException)
        assertTrue("sync-api: the server sees the probe close within 1 s", peerClosed.await(1_000, TimeUnit.MILLISECONDS))
    }

    // ---------- https (no certificates here: a plain-text server must fail the handshake) ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `an https URL answered by a plain-text server is answered false`() = runBlocking<Unit> {
        val server = newServer { socket, _ ->
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = FakeResolver { listOf(LOOPBACK) }
        val result = probeServiceBaseUrl("https://whisper-server:${server.port}/", resolver)
        assertFalse("sync-api: the TLS handshake with a plain-text server fails", result)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
    }

    // ---------- source pins of the TLS wrapper (certificates are not available here) ----------

    private fun probeSource(): String {
        val file = File("src/main/kotlin/dev/breaker/server/syncapi/admin/TranscriptionServiceProbe.kt")
        assertTrue("sync-api: the source file must exist: ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    @Test
    fun `the TLS socket is layered over the connected socket with the host name, the port and true`() {
        val source = probeSource()
        val calls = Regex("""createSocket\(""").findAll(source).count()
        assertEquals("sync-api: the probe creates exactly one TLS socket", 1, calls)
        val exact = Regex("""createSocket\(\s*plain\s*,\s*target\.hostName\s*,\s*target\.port\s*,\s*true\s*\)""").findAll(source).count()
        assertEquals("sync-api: that socket is layered over the connected one with the host NAME as the second argument, never the address", 1, exact)
    }

    @Test
    fun `the TLS endpoint identification is HTTPS and the SNI server name is set`() {
        val source = probeSource()
        assertTrue("sync-api: endpoint identification is HTTPS", source.contains("\"HTTPS\""))
        assertTrue("sync-api: the SNI server name is set", source.contains("SNIHostName("))
    }

    // ---------- slow host name lookup ----------

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a host name lookup that never answers is given up on within the total timeout`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            socket.awaitPeerClose()
        }
        val resolver = SlowResolver(2000L)
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver, CONNECT_MS, TOTAL_MS)
        val elapsed = elapsedMs(started)
        assertFalse("sync-api: a lookup that never answers is down", result)
        assertTrue("sync-api: given up within ${TOTAL_MS + 500} ms, took $elapsed ms", elapsed < TOTAL_MS + 500)
        assertEquals("sync-api: the name is resolved once", 1, resolver.hosts.size)
        Thread.sleep((2600L - elapsed).coerceAtLeast(0L))
        assertEquals("sync-api: a lookup that answers late connects nowhere", 0, server.connections)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a probe cancelled during a slow lookup is cancelled at once`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            socket.awaitPeerClose()
        }
        val resolver = SlowResolver(2000L)
        val job = launch(Dispatchers.Default) {
            probeServiceBaseUrl(url("whisper-server", server.port), resolver, CONNECT_MS, TOTAL_MS)
        }
        delay(200)
        job.cancel()
        val cancelStarted = System.nanoTime()
        val joined = withTimeoutOrNull(700) { job.join() }
        val joinElapsed = elapsedMs(cancelStarted)
        assertTrue("sync-api: the cancelled job reports cancelled", job.isCancelled)
        assertTrue("sync-api: the join returns within 700 ms of the cancel, took $joinElapsed ms", joined != null && joinElapsed < 700)
    }

    @Test(timeout = TEST_TIMEOUT_MS)
    fun `a host name lookup slower than the connect timeout but inside the total is used`() = runBlocking<Unit> {
        val server = newServer { socket, srv ->
            srv.record(socket.readHead())
            answer(socket, "HTTP/1.1 200 OK")
        }
        val resolver = SlowResolver(500L)
        val started = System.nanoTime()
        val result = probeServiceBaseUrl(url("whisper-server", server.port), resolver, CONNECT_MS, TOTAL_MS)
        val elapsed = elapsedMs(started)
        assertTrue("sync-api: a slow lookup inside the total is used", result)
        assertEquals("sync-api: the listener saw one connection", 1, server.connections)
    }
}
