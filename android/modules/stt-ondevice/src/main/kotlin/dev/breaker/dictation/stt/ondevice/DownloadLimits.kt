package dev.breaker.dictation.stt.ondevice

import dev.breaker.shared.models.ModelEntry
import java.net.URI

/**
 * Every bound the real fetcher works within.
 *
 * All values are plain parameters so a test can tighten any of them. The
 * defaults suit a phone on mobile data fetching from the release host.
 *
 * Two address rules stand here: [isAllowed] for GitHub, from the host sets and [maxRedirects], and
 * [isServerAddress] for the user's own server, which needs no list because the user names the server.
 *
 * @property connectTimeoutMillis longest wait for a connection to open.
 * @property readTimeoutMillis longest wait for the next bytes of a reply.
 * @property totalTimeoutMillis longest time for one whole fetch, so a body
 *   that trickles in cannot outlast the per-read timeout forever.
 * @property stallTimeoutMillis longest gap between two chunks of a body before the
 *   fetch is called stalled. The per-read timeout bounds one blocked read, but a
 *   trickling body resets it on every byte; a byte-gap this long is a stall, not a
 *   slow honest link, and sits far below [totalTimeoutMillis].
 * @property maxRedirects most redirects followed for one fetch.
 * @property firstHopHosts GitHub hosts the first request may go to.
 * @property redirectHosts hosts a redirect of GitHub may go to.
 * @property progressStepBytes bytes received between two progress reports (4 MiB).
 */
data class DownloadLimits(
    val connectTimeoutMillis: Int = 15_000,
    val readTimeoutMillis: Int = 30_000,
    val totalTimeoutMillis: Long = 3_600_000L,
    val stallTimeoutMillis: Long = 120_000L,
    val maxRedirects: Int = 5,
    val firstHopHosts: Set<String> = setOf("api.github.com"),
    val redirectHosts: Set<String> = setOf("release-assets.githubusercontent.com"),
    val progressStepBytes: Long = 4_194_304L,
) {
    /**
     * The largest body accepted for [entry].
     *
     * The registry size is given to the nearest whole MiB, so the true size
     * is always below that figure plus one MiB.
     */
    fun modelCapBytes(entry: ModelEntry): Long = (entry.sizeMb.toLong() + 1L) * 1_048_576L

    /**
     * The GitHub rule: the whole address policy for one request that is not to the user's own server.
     *
     * An address is allowed when it is https, its host is in the set for this
     * hop (the first request or a later redirect), it carries no user-info,
     * and its port is the default one or 443.
     */
    internal fun isAllowed(url: URI, hopIndex: Int): Boolean {
        val scheme = url.scheme
        if (scheme == null) return false
        if (!isHttpsScheme(scheme)) return false
        val host = url.host
        if (host == null) return false
        val lowerHost = host.lowercase()
        val hosts = if (hopIndex == 0) firstHopHosts else redirectHosts
        if (!hosts.contains(lowerHost)) return false
        if (url.userInfo != null) return false
        val port = url.port
        if (port == -1) return true
        return port == 443
    }

    /**
     * The server rule: true when [url] is on the [origin] (`scheme://host[:port]`) of the user's own server.
     *
     * Scheme, host and port must all be the same, so plain http passes only when the user's server itself is
     * plain http, and a user who set https is never moved down to it. A missing port is the default of the
     * scheme, the host is compared in lower case, and the path of either one does not count. An address with
     * user-info is never on the server, and none is when [origin] is null or not usable.
     */
    internal fun isServerAddress(url: URI, origin: String?): Boolean {
        if (origin == null) return false
        val server = parseAddress(origin)?.let(::originOf) ?: return false
        return originOf(url) == server
    }
}

/** What two addresses must share to be the same server. */
private data class AddressOrigin(val https: Boolean, val host: String, val port: Int)

/**
 * The origin of [address], or null when it has none this module would call. The host is read from the text of
 * the address: `URI.getHost` is null for a name with an underscore, which the settings screen accepts.
 */
private fun originOf(address: URI): AddressOrigin? {
    val scheme = address.scheme ?: return null
    val https = isHttpsScheme(scheme)
    if (!https && scheme.lowercase() != "http") return null
    val authority = address.rawAuthority ?: return null
    if (authority.any { it == '@' || it.code !in 0x21..0x7e }) return null
    val colon = if (authority.startsWith('[')) authority.indexOf(']') + 1 else authority.indexOf(':')
    val hostEnd = if (colon < 0) authority.length else colon
    if (hostEnd == 0) return null
    val port = portOf(authority.substring(hostEnd), if (https) 443 else 80) ?: return null
    return AddressOrigin(https, authority.substring(0, hostEnd).lowercase(), port)
}

/** The port in [text], the rest of an authority after its host: [default] when it is empty, null when it is no port. */
private fun portOf(text: String, default: Int): Int? {
    if (text.isEmpty()) return default
    val digits = text.substring(1)
    if (text[0] != ':' || digits.length !in 1..5 || !digits.all { it in '0'..'9' }) return null
    return digits.toInt().takeIf { it in 1..65_535 }
}

internal fun isHttpsScheme(scheme: String): Boolean = scheme.length == 5 && scheme.lowercase() == "https"
