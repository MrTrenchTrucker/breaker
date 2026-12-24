package dev.breaker.server.whisper.worker

import java.net.InetAddress
import java.net.URI

// A copy of the rule sync-api applies to the address an admin saves: modules do not import each other, and an
// address that is refused while it is typed must be refused when a name leads to it.

/**
 * True when [address] must not be connected to. IPv4: 0.0.0.0/8 and 169.254.0.0/16. IPv6: the unspecified
 * address, fe80::/10, and the IPv4-mapped, IPv4-compatible and NAT64 forms whose embedded IPv4 address is refused.
 * Loopback and private addresses are allowed: a speech service at home runs there.
 */
internal fun isRefusedAddress(address: InetAddress): Boolean {
    val raw = address.address
    if (raw.size == 4) return isRefusedIpv4(raw, 0)
    if (raw.size != 16) return true
    if (allZero(raw, 0, 16)) return true
    if (unsigned(raw, 0) == 0xFE && (unsigned(raw, 1) and 0xC0) == 0x80) return true
    if (allZero(raw, 0, 15) && unsigned(raw, 15) == 1) return false
    val mapped = allZero(raw, 0, 10) && unsigned(raw, 10) == 0xFF && unsigned(raw, 11) == 0xFF
    val compatible = allZero(raw, 0, 12)
    val nat64 = unsigned(raw, 0) == 0x00 && unsigned(raw, 1) == 0x64 &&
        unsigned(raw, 2) == 0xFF && unsigned(raw, 3) == 0x9B && allZero(raw, 4, 12)
    if (!mapped && !compatible && !nat64) return false
    return isRefusedIpv4(raw, 12)
}

/**
 * True when the host of [uri] is a literal address that [isRefusedAddress] refuses. A literal never reaches the
 * name resolver, so it is checked here. A name answers false and is never looked up.
 */
internal fun refusesLiteralHost(uri: URI): Boolean {
    val host = uri.host ?: return false
    val address = try {
        InetAddress.ofLiteral(host.removePrefix("[").removeSuffix("]"))
    } catch (e: IllegalArgumentException) {
        return false
    }
    return isRefusedAddress(address)
}

/** One byte of an address as an unsigned value from 0 to 255. */
private fun unsigned(raw: ByteArray, index: Int): Int = raw[index].toInt() and 0xFF

/** True when every byte from [start] (inclusive) to [end] (exclusive) is zero. */
private fun allZero(raw: ByteArray, start: Int, end: Int): Boolean = (start until end).all { raw[it].toInt() == 0 }

/** True for 0.0.0.0/8 and 169.254.0.0/16, the four bytes of which start at [offset]. */
private fun isRefusedIpv4(raw: ByteArray, offset: Int): Boolean {
    val first = unsigned(raw, offset)
    return first == 0 || (first == 169 && unsigned(raw, offset + 1) == 254)
}
