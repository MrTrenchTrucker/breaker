package dev.breaker.server.syncapi.settings

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * True when both addresses name the same server: scheme and host without regard to letter case, and the port
 * with 80 or 443 filled in. The path does not count. An address that cannot be read is not the same as any
 * other, not even as itself, so a key is dropped rather than sent to the wrong server.
 */
internal fun sameServiceOrigin(a: String, b: String): Boolean {
    val first = serviceOrigin(a) ?: return false
    return first == serviceOrigin(b)
}

/**
 * The number a saved row is marked with: the first 8 bytes of SHA-256 over scheme://host:port in the form
 * [sameServiceOrigin] compares, a line break and the API key (nothing when there is none), with the top bit
 * cleared, so it is never negative and fits the INTEGER column. A row counts only while its address and its key
 * give the number saved with it. An address that cannot be read is hashed as it stands.
 *
 * The number stands in no answer and no log, like the key: with it a guessed key could be tried out.
 */
internal fun serviceMark(baseUrl: String, apiKey: String?): Long {
    val text = (serviceOrigin(baseUrl) ?: baseUrl) + "\n" + apiKey.orEmpty()
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return ByteBuffer.wrap(digest).getLong() and Long.MAX_VALUE
}

/** [baseUrl] as scheme://host:port in lower case with the port written out, or null when it cannot be read. */
private fun serviceOrigin(baseUrl: String): String? {
    val schemeEnd = baseUrl.indexOf("://")
    if (schemeEnd < 0) return null
    val scheme = baseUrl.substring(0, schemeEnd).lowercase()
    val defaultPort = when (scheme) {
        "http" -> 80
        "https" -> 443
        else -> return null
    }
    val authority = baseUrl.substring(schemeEnd + 3).substringBefore('/')
    for (ch in authority) {
        if (ch.code < 0x21 || ch.code > 0x7E || ch in "@?#\\") return null
    }
    // A bracketed IPv6 literal has colons of its own, so its port is looked for after the closing bracket.
    val hostEnd = if (authority.startsWith("[")) authority.indexOf(']') + 1 else authority.substringBefore(':').length
    if (hostEnd == 0) return null
    val host = authority.substring(0, hostEnd).lowercase()
    val rest = authority.substring(hostEnd)
    val port = when {
        rest.isEmpty() -> defaultPort
        rest.startsWith(":") -> portValue(rest.substring(1)) ?: return null
        else -> return null
    }
    return "$scheme://$host:$port"
}

/** The value of a port of ASCII digits from 1 to 65535, or null. */
private fun portValue(text: String): Int? {
    for (ch in text) {
        if (ch !in '0'..'9') return null
    }
    val value = text.toIntOrNull() ?: return null
    return if (value in 1..65535) value else null
}
