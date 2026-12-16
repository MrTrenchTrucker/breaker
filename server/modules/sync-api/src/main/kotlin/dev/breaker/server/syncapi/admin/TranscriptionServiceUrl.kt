package dev.breaker.server.syncapi.admin

/** The longest base URL the admin route stores or probes, in characters. */
internal const val MAX_SERVICE_URL_LENGTH: Int = 2048

/**
 * True when [text] is a base URL the admin route accepts. Pure: no socket, no name lookup, no clock.
 * Accepts: a scheme of http or https in any letter case; a length from 1 to MAX_SERVICE_URL_LENGTH;
 * only printable ASCII from 0x21 to 0x7E; an authority with a host and an optional port; an optional path.
 * The host is a name of dot-separated labels of 1 to 63 characters, each label of ASCII letters,
 * digits, '-' and '_', with no label starting or ending with '-' or '_', or a bracketed IPv6 literal
 * of hex digits, ':' and '.'. The port, when present, is 1 to 65535 in ASCII digits.
 * Refuses: userinfo (a '@' in the authority), a query, a fragment, an empty host, a host that ends in '.',
 * a non-ASCII host, an empty or non-digit port.
 * Refuses the literal link-local and unspecified hosts: a dotted quad in 169.254.0.0/16 or 0.0.0.0/8,
 * a bracketed IPv6 literal in fe80::/10, and the unspecified address. A bracketed IPv6 literal is refused when
 * its embedded IPv4 address is link-local or zero-network: a dotted tail, an IPv4-mapped or IPv4-compatible
 * form, or the 64:ff9b NAT64 prefix. A bracketed literal that cannot be parsed, or has fewer than two colons,
 * is refused; the loopback address is allowed. Refuses a name host whose last
 * label is all digits or starts with 0x, which a resolver may read as a numeric address, and a dotted quad
 * with a multi-digit label that starts with '0', which a resolver may read as octal.
 * This function is the early, pure check: it does no name lookup, so a name that resolves to a refused
 * address passes it. The check of the address a name resolves to is made where the probe connects.
 * Private and loopback addresses are allowed.
 */
internal fun isAcceptableServiceBaseUrl(text: String): Boolean {
    // Length first: a base URL is 1 to MAX_SERVICE_URL_LENGTH characters.
    if (text.length < 1 || text.length > MAX_SERVICE_URL_LENGTH) return false

    // Only printable ASCII from 0x21 to 0x7E: this refuses a space, control characters and non-ASCII text.
    for (ch in text) {
        if (ch.code < 0x21 || ch.code > 0x7E) return false
    }

    // Scheme: http or https, any letter case.
    if (!text.startsWith("http://", ignoreCase = true) && !text.startsWith("https://", ignoreCase = true)) return false

    // No query and no fragment: a stored base URL carries neither.
    if (text.indexOf('?') >= 0 || text.indexOf('#') >= 0) return false

    val schemeEnd = text.indexOf("://") + 3
    // The authority runs from the scheme to the first '/'; a query or fragment was refused above.
    var cut = schemeEnd
    while (cut < text.length && text[cut] != '/') cut++
    val authority = text.substring(schemeEnd, cut)

    // Userinfo is refused: a secret has no place in a stored base URL.
    if (authority.contains('@')) return false
    if (authority.isEmpty()) return false

    // Host and optional port. A bracketed IPv6 literal holds hex digits, ':' and '.'; a name host runs to the first ':'.
    val host: String
    val portText: String?
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close < 0) return false
        val inner = authority.substring(1, close)
        if (inner.isEmpty()) return false
        for (ch in inner) {
            val hexDigit = (ch in '0'..'9') || (ch in 'a'..'f') || (ch in 'A'..'F')
            if (!hexDigit && ch != ':' && ch != '.') return false
        }
        if (isRefusedIpv6Literal(inner)) return false
        host = authority
        val rest = authority.substring(close + 1)
        portText = when {
            rest.isEmpty() -> null
            rest.startsWith(":") -> rest.substring(1)
            else -> return false
        }
    } else {
        val colon = authority.indexOf(':')
        if (colon < 0) {
            host = authority
            portText = null
        } else {
            host = authority.substring(0, colon)
            portText = authority.substring(colon + 1)
        }
    }

    // A host is required, and a host never ends in a dot.
    if (host.isEmpty()) return false
    if (host.endsWith(".")) return false

    // The name-host label rule, and the SSRF guard: a name host is dot-separated labels of
    // 1 to 63 characters, each label of ASCII letters, digits, '-' and '_', with no label starting
    // or ending with '-' or '_'. A bracketed IPv6 literal checked its own set above.
    if (!host.startsWith("[")) {
        for (label in host.split('.')) {
            if (label.length < 1 || label.length > 63) return false
            if (!labelEdgeOk(label)) return false
            for (ch in label) {
                if (!((ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '-' || ch == '_')) {
                    return false
                }
            }
        }
        if (isRefusedNameHost(host)) return false
    }

    // The port, when present, is ASCII digits and 1 to 65535; an empty port is refused.
    if (portText != null) {
        if (portText.isEmpty()) return false
        var port = 0
        for (ch in portText) {
            if (ch < '0' || ch > '9') return false
            port = port * 10 + (ch - '0')
            if (port > 65535) return false
        }
        if (port < 1) return false
    }
    return true
}

/** A label may not start or end with '-' or '_'. The caller checks that the label is not empty before it calls this. */
private fun labelEdgeOk(label: String): Boolean {
    val first = label.first()
    val last = label.last()
    return first != '-' && first != '_' && last != '-' && last != '_'
}

/**
 * The four values of a plain dotted quad: exactly four labels of ASCII digits, each from 0 to 255.
 * Returns null for any other host.
 */
private fun dottedQuadValues(host: String): IntArray? {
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
 * True for a name host that a resolver may read as a numeric address. A plain dotted quad is refused when it
 * is link-local or zero-network, or when one of its labels has more than one digit and starts with '0' (read
 * as octal). Any other host is refused when its last label is all digits or starts with 0x.
 */
private fun isRefusedNameHost(host: String): Boolean {
    val quad = dottedQuadValues(host)
    if (quad != null) {
        if (host.split('.').any { it.length > 1 && it.startsWith("0") }) return true
        return (quad[0] == 169 && quad[1] == 254) || quad[0] == 0
    }
    val last = host.substringAfterLast('.')
    if (last.isNotEmpty() && last.all { it in '0'..'9' }) return true
    return last.startsWith("0x", ignoreCase = true)
}

/**
 * True for the text between the brackets of an IPv6 literal that must be refused: a literal that does not parse,
 * the unspecified address (every group zero, in any spelling), a literal whose first group lies in fe80 to febf
 * (fe80::/10), or a literal whose embedded IPv4 address is in 169.254.0.0/16 or 0.0.0.0/8. The embedded address is
 * the dotted tail, the last two groups of an IPv4-mapped or IPv4-compatible form, or the last two groups of the
 * 64:ff9b NAT64 prefix. The loopback address is allowed.
 */
private fun isRefusedIpv6Literal(inner: String): Boolean {
    val groups = parseIpv6Groups(inner) ?: return true
    if (groups.all { it == 0 }) return true
    if (groups[0] in 0xFE80..0xFEBF) return true
    if ((0..6).all { groups[it] == 0 } && groups[7] == 1) return false
    val dotted = inner.substringAfterLast(':').contains('.')
    val mappedOrCompatible = (0..4).all { groups[it] == 0 } && (groups[5] == 0 || groups[5] == 0xFFFF)
    val nat64 = groups[0] == 0x0064 && groups[1] == 0xFF9B
    if (!dotted && !mappedOrCompatible && !nat64) return false
    val first = groups[6] shr 8
    val second = groups[6] and 0xFF
    return (first == 169 && second == 254) || first == 0
}

/**
 * Parses the text between the brackets of an IPv6 literal into its eight 16-bit groups, or returns null when the
 * text is not a valid literal: fewer than two colons, two '::', an empty group, a group over four hex digits,
 * too many or too few groups, or a dotted tail that is not four decimal labels from 0 to 255 with no leading zero.
 * A dotted tail is an IPv4 address that fills the last two groups.
 */
private fun parseIpv6Groups(inner: String): IntArray? {
    if (inner.count { it == ':' } < 2) return null
    val lastColon = inner.lastIndexOf(':')
    val lastPart = inner.substring(lastColon + 1)
    val tail: List<Int>
    val body: String
    if (lastPart.contains('.')) {
        if (lastPart.split('.').any { it.length > 1 && it.startsWith('0') }) return null
        val quad = dottedQuadValues(lastPart) ?: return null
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
        front = ipv6GroupList(body.substring(0, compressAt)) ?: return null
        back = (ipv6GroupList(body.substring(compressAt + 2)) ?: return null) + tail
    } else {
        front = ipv6GroupList(body) ?: return null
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
private fun ipv6GroupList(text: String): List<Int>? {
    if (text.isEmpty()) return emptyList()
    val values = ArrayList<Int>()
    for (piece in text.split(':')) {
        if (piece.isEmpty() || piece.length > 4) return null
        values.add(hexGroupValue(piece) ?: return null)
    }
    return values
}

/** The value of one IPv6 group written as hex digits with leading zeros allowed, or null when it is not one. */
private fun hexGroupValue(group: String): Int? {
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
