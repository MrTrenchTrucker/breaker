package dev.breaker.server.syncapi.admin

import java.net.InetAddress

/**
 * The address of a literal host, read from its text with no name lookup: [text] is a dotted quad when
 * [bracketed] is false, and the text between the brackets of an IPv6 literal when it is true.
 * Returns null when [text] is not a literal this parser reads (a name, or a malformed literal).
 */
internal fun probeLiteralAddress(text: String, bracketed: Boolean): InetAddress? {
    if (bracketed) {
        val groups = probeIpv6Groups(text) ?: return null
        val raw = ByteArray(16)
        for (i in 0 until 8) {
            raw[2 * i] = (groups[i] shr 8).toByte()
            raw[2 * i + 1] = groups[i].toByte()
        }
        return InetAddress.getByAddress(raw)
    }
    val quad = probeDottedQuad(text) ?: return null
    return InetAddress.getByAddress(ByteArray(4) { quad[it].toByte() })
}

/**
 * True when [address] must not be connected to. IPv4: 0.0.0.0/8 and 169.254.0.0/16. IPv6: the unspecified
 * address, fe80::/10, and the IPv4-mapped, IPv4-compatible and NAT64 forms whose embedded IPv4 address is refused.
 * The IPv6 loopback address (::1, whether it was written as a literal or resolved from a name) and private and
 * IPv4 loopback addresses are allowed.
 */
internal fun isRefusedProbeAddress(address: InetAddress): Boolean {
    val raw = address.address
    if (raw.size == 4) return isRefusedIpv4(raw, 0)
    if (raw.size != 16) return true
    if (probeAllZero(raw, 0, 16)) return true
    if (probeByte(raw, 0) == 0xFE && (probeByte(raw, 1) and 0xC0) == 0x80) return true
    if (probeAllZero(raw, 0, 15) && probeByte(raw, 15) == 1) return false
    val mapped = probeAllZero(raw, 0, 10) && probeByte(raw, 10) == 0xFF && probeByte(raw, 11) == 0xFF
    val compatible = probeAllZero(raw, 0, 12)
    val nat64 = probeByte(raw, 0) == 0x00 && probeByte(raw, 1) == 0x64 &&
        probeByte(raw, 2) == 0xFF && probeByte(raw, 3) == 0x9B && probeAllZero(raw, 4, 12)
    if (!mapped && !compatible && !nat64) return false
    return isRefusedIpv4(raw, 12)
}

/** One byte of an address as an unsigned value from 0 to 255. */
private fun probeByte(raw: ByteArray, index: Int): Int = raw[index].toInt() and 0xFF

/** True when every byte from [start] (inclusive) to [end] (exclusive) is zero. */
private fun probeAllZero(raw: ByteArray, start: Int, end: Int): Boolean {
    for (i in start until end) {
        if (probeByte(raw, i) != 0) return false
    }
    return true
}

/** True for 0.0.0.0/8 and 169.254.0.0/16, the four bytes of which start at [offset]. */
private fun isRefusedIpv4(raw: ByteArray, offset: Int): Boolean {
    val first = probeByte(raw, offset)
    val second = probeByte(raw, offset + 1)
    return first == 0 || (first == 169 && second == 254)
}

/**
 * The four values of a plain dotted quad: exactly four labels of ASCII digits, each from 0 to 255.
 * Returns null for any other host.
 */
private fun probeDottedQuad(host: String): IntArray? {
    val labels = host.split('.')
    if (labels.size != 4) return null
    val values = IntArray(4)
    for (i in 0..3) {
        val label = labels[i]
        if (label.isEmpty()) return null
        var value = 0
        for (ch in label) {
            if (ch !in '0'..'9') return null
            value = value * 10 + (ch - '0')
            if (value > 255) return null
        }
        values[i] = value
    }
    return values
}

/**
 * Parses the text between the brackets of an IPv6 literal into its eight 16-bit groups, or returns null when the
 * text is not a valid literal: fewer than two colons, two '::', an empty group, a group over four hex digits,
 * too many or too few groups, or a dotted tail that is not four decimal labels from 0 to 255 with no leading zero.
 * A dotted tail is an IPv4 address that fills the last two groups.
 */
private fun probeIpv6Groups(inner: String): IntArray? {
    if (inner.count { it == ':' } < 2) return null
    val lastColon = inner.lastIndexOf(':')
    val lastPart = inner.substring(lastColon + 1)
    val tail: List<Int>
    val body: String
    if (lastPart.contains('.')) {
        if (lastPart.split('.').any { it.length > 1 && it.startsWith('0') }) return null
        val quad = probeDottedQuad(lastPart) ?: return null
        tail = listOf((quad[0] shl 8) or quad[1], (quad[2] shl 8) or quad[3])
        val cut = inner.substring(0, lastColon + 1)
        body = if (cut.endsWith("::")) cut else cut.dropLast(1)
    } else {
        tail = emptyList()
        body = inner
    }
    val compressAt = body.indexOf("::")
    if (compressAt >= 0 && body.indexOf("::", compressAt + 1) >= 0) return null
    val front: List<Int>
    val back: List<Int>
    if (compressAt >= 0) {
        front = probeGroupList(body.substring(0, compressAt)) ?: return null
        back = (probeGroupList(body.substring(compressAt + 2)) ?: return null) + tail
    } else {
        front = probeGroupList(body) ?: return null
        back = tail
    }
    val written = front.size + back.size
    if (compressAt >= 0) {
        if (written > 7) return null
    } else if (written != 8) {
        return null
    }
    val groups = IntArray(8)
    for (i in front.indices) groups[i] = front[i]
    for (i in back.indices) groups[8 - back.size + i] = back[i]
    return groups
}

/** The 16-bit groups of colon-separated hex text, or null when a group is empty, over four digits or not hex. */
private fun probeGroupList(text: String): List<Int>? {
    if (text.isEmpty()) return emptyList()
    val values = ArrayList<Int>()
    for (piece in text.split(':')) {
        if (piece.isEmpty() || piece.length > 4) return null
        values.add(probeHexGroup(piece) ?: return null)
    }
    return values
}

/** The value of one IPv6 group written as hex digits with leading zeros allowed, or null when it is not one. */
private fun probeHexGroup(group: String): Int? {
    val significant = group.trimStart('0')
    if (significant.length > 4) return null
    var value = 0
    for (ch in significant) {
        val digit = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> return null
        }
        value = value * 16 + digit
    }
    return value
}
