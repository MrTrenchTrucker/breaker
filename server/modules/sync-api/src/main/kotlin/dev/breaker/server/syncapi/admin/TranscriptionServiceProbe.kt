package dev.breaker.server.syncapi.admin

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Timer
import java.util.TimerTask
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Resolves a host name to addresses. Throws java.net.UnknownHostException (or any Exception) when it cannot. */
internal fun interface HostResolver {
    fun resolve(host: String): List<InetAddress>
}

/** The system resolver: InetAddress.getAllByName(host).toList(). */
internal object SystemHostResolver : HostResolver {
    override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
}

/**
 * Scope that runs host-name lookups. A lookup still running after its timeout is abandoned on purpose:
 * it holds one thread of [Dispatchers.IO] until the resolver returns. The SupervisorJob keeps one slow
 * lookup from cancelling the others.
 */
private val lookupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * True when the service answered an HTTP/1.0 or HTTP/1.1 status line. Only the status line is read; the body is
 * never read and redirects are never followed. A name host is resolved once, and every address it resolves to must
 * be acceptable, or the answer is false with no connection. The probe connects to the first address only.
 * [connectTimeoutMs] bounds the connect and [totalTimeoutMs] bounds the whole probe.
 */
internal suspend fun probeServiceBaseUrl(url: String, resolver: HostResolver = SystemHostResolver, connectTimeoutMs: Int = 1000, totalTimeoutMs: Int = 2000): Boolean {
    if (!isAcceptableServiceBaseUrl(url)) return false
    val target = parseProbeTarget(url) ?: return false
    val deadlineNs = System.nanoTime() + totalTimeoutMs.toLong() * NANOS_PER_MILLI
    return try {
        val literal = probeLiteralAddress(target.hostName, target.bracketed)
        val addresses: List<InetAddress> = when {
            literal != null -> listOf(literal)
            target.bracketed -> emptyList()
            else -> {
                val lookup = lookupScope.async { resolver.resolve(target.hostName) }
                val resolved = withTimeoutOrNull(remainingMillis(deadlineNs)) { lookup.await() }
                if (resolved == null) {
                    lookup.cancel()
                    return false
                }
                resolved
            }
        }
        when {
            addresses.isEmpty() -> false
            addresses.any { isRefusedProbeAddress(it) } -> false
            else -> probeAddress(target, addresses.first(), deadlineNs, connectTimeoutMs)
        }
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        false
    }
}

/** What the probe needs from a base URL. [hostName] is the name, or the literal text without its brackets. */
private class ProbeTarget(
    val tls: Boolean,
    val hostName: String,
    val bracketed: Boolean,
    val isIpLiteral: Boolean,
    val port: Int,
    val hostHeader: String,
    val path: String,
)

/** Reads scheme, host, port and path from a base URL the validator has accepted. Returns null for any other text. */
private fun parseProbeTarget(text: String): ProbeTarget? {
    val schemeEnd = text.indexOf("://")
    if (schemeEnd < 0) return null
    val tls = text.substring(0, schemeEnd).lowercase() == "https"
    val authorityStart = schemeEnd + 3
    var cut = authorityStart
    while (cut < text.length && text[cut] != '/') cut++
    val path = if (cut < text.length) text.substring(cut) else "/"
    val authority = text.substring(authorityStart, cut)
    val bracketed = authority.startsWith("[")
    val hostAsWritten: String
    val portText: String?
    if (bracketed) {
        val close = authority.indexOf(']')
        if (close < 0) return null
        hostAsWritten = authority.substring(0, close + 1)
        val rest = authority.substring(close + 1)
        portText = when {
            rest.isEmpty() -> null
            rest.startsWith(":") -> rest.substring(1)
            else -> return null
        }
    } else {
        val colon = authority.indexOf(':')
        hostAsWritten = if (colon < 0) authority else authority.substring(0, colon)
        portText = if (colon < 0) null else authority.substring(colon + 1)
    }
    if (hostAsWritten.isEmpty()) return null
    val defaultPort = if (tls) 443 else 80
    val port = if (portText == null) defaultPort else (portText.toIntOrNull() ?: return null)
    val hostName = if (bracketed) hostAsWritten.substring(1, hostAsWritten.length - 1) else hostAsWritten
    val isIpLiteral = bracketed || probeLiteralAddress(hostName, false) != null
    val hostHeader = if (port == defaultPort) hostAsWritten else "$hostAsWritten:$port"
    return ProbeTarget(tls, hostName, bracketed, isIpLiteral, port, hostHeader, path)
}

/** Runs the blocking exchange on the IO dispatcher, against the one address that was checked. */
private suspend fun probeAddress(target: ProbeTarget, address: InetAddress, deadlineNs: Long, connectTimeoutMs: Int): Boolean =
    withContext(Dispatchers.IO) { exchangeWithAddress(this, target, address, deadlineNs, connectTimeoutMs) }

/**
 * The blocking half of the probe: connect to [address], send the request, read the status line. Every socket is
 * closed in the finally block. A watchdog closes the socket at the deadline, so a TLS handshake or a blocked write
 * cannot hold the answer past the total timeout.
 */
private fun exchangeWithAddress(
    scope: CoroutineScope,
    target: ProbeTarget,
    address: InetAddress,
    deadlineNs: Long,
    connectTimeoutMs: Int,
): Boolean {
    val plain = Socket()
    val watchdog = Timer("probe-watchdog", true)
    var socket: Socket = plain
    try {
        watchdog.schedule(closeSocketAt(plain), remainingMillis(deadlineNs))
        val connectMs = minOf(connectTimeoutMs.toLong(), remainingMillis(deadlineNs)).coerceAtLeast(1L).toInt()
        plain.connect(InetSocketAddress(address, target.port), connectMs)
        if (target.tls) {
            plain.soTimeout = remainingMillis(deadlineNs).toInt()
            socket = wrapTls(plain, target)
        }
        socket.soTimeout = POLL_MILLIS
        val out = socket.getOutputStream()
        out.write(requestBytes(target))
        out.flush()
        val line = readStatusLine(scope, socket.getInputStream(), deadlineNs) ?: return false
        return statusLinePattern.containsMatchIn(line)
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        return false
    } finally {
        watchdog.cancel()
        closeSocketQuietly(socket)
        closeSocketQuietly(plain)
    }
}

/** Layers TLS over the connected socket. The certificate is checked against the host name, not the pinned address. */
private fun wrapTls(plain: Socket, target: ProbeTarget): SSLSocket {
    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
    val tls = factory.createSocket(plain, target.hostName, target.port, true) as SSLSocket
    val params = tls.sslParameters
    params.endpointIdentificationAlgorithm = "HTTPS"
    if (!target.isIpLiteral) params.serverNames = listOf(SNIHostName(target.hostName))
    tls.sslParameters = params
    tls.startHandshake()
    return tls
}

/**
 * Reads up to [MAX_STATUS_LINE_BYTES] bytes up to the first line feed, in short reads that check the deadline and
 * the coroutine between reads. Returns null when the line does not end in time, or the stream ends first.
 */
private fun readStatusLine(scope: CoroutineScope, input: InputStream, deadlineNs: Long): String? {
    val line = ByteArray(MAX_STATUS_LINE_BYTES)
    var count = 0
    while (count < line.size) {
        scope.ensureActive()
        if (System.nanoTime() >= deadlineNs) return null
        val next = try {
            input.read()
        } catch (e: SocketTimeoutException) {
            continue
        }
        if (next < 0) return null
        if (next == '\n'.code) return String(line, 0, count, Charsets.US_ASCII)
        line[count] = next.toByte()
        count++
    }
    return null
}

/** The request the probe sends: exactly four headers and no credential of any kind. */
private fun requestBytes(target: ProbeTarget): ByteArray {
    val text = "GET ${target.path} HTTP/1.1\r\n" +
        "Host: ${target.hostHeader}\r\n" +
        "Connection: close\r\n" +
        "Accept: */*\r\n" +
        "User-Agent: breaker-probe\r\n" +
        "\r\n"
    return text.toByteArray(Charsets.US_ASCII)
}

/** Milliseconds left until [deadlineNs]. Throws when the deadline has passed, and the caller answers false. */
private fun remainingMillis(deadlineNs: Long): Long {
    val left = (deadlineNs - System.nanoTime()) / NANOS_PER_MILLI
    if (left <= 0L) throw SocketTimeoutException("probe deadline passed")
    return left
}

/** A task that closes [socket] when it runs. */
private fun closeSocketAt(socket: Socket): TimerTask = object : TimerTask() {
    override fun run() {
        closeSocketQuietly(socket)
    }
}

private fun closeSocketQuietly(socket: Socket) {
    try {
        socket.close()
    } catch (e: IOException) {
        // Already closed.
    }
}

private const val MAX_STATUS_LINE_BYTES = 256
private const val POLL_MILLIS = 100
private const val NANOS_PER_MILLI = 1_000_000L
private val statusLinePattern = Regex("^HTTP/1\\.[01] [0-9]{3}")
