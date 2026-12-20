package dev.breaker.dictation.ui.screen.settings

/*
 * The server address the person types on the settings screen, and the one small rule
 * that decides whether it may be stored. The stored form is a list of up to three
 * addresses, in probe order ([acceptedList]); [accepted] is the rule for one entry.
 *
 * The rule is a deliberate copy of the address rule of the http module. The ui module
 * reaches only core, so it cannot call that one, and the copy is kept to the same shape:
 * an http or https address, a host, an optional port and an optional path, with no user
 * name, query, fragment or IPv6 literal. It is pure Kotlin, so a plain JVM test loads it.
 *
 * The rule fails closed. It never changes the text it accepts, except for cutting the
 * spaces at its two ends, so what is stored is what the person typed.
 */

/** The address rule for the settings screen's server field, and the key the field writes. */
internal object ServerAddressEntry {

    /**
     * How long after a server field takes focus the screen waits before it asks to be shown, so the soft
     * keyboard has opened first. The wait is the view's own delayed work; this constant only names the time.
     */
    const val KEYBOARD_SETTLE_MS: Long = 300L

    /** The stored key of the server address; the same name the settings file uses. */
    const val KEY = "server_url"

    /** The longest address accepted, in characters, after its spaces are cut. */
    private const val MAX_LENGTH = 2000

    /** The highest port number accepted. */
    private const val MAX_PORT = 65535

    /** The longest port text accepted, in digits. */
    private const val MAX_PORT_DIGITS = 5

    /** The highest character code of a text that is still ASCII. */
    private const val ASCII_LIMIT = 127

    /** The text to store for [typed], or null when the address is refused. Empty after trimming gives "". */
    fun accepted(typed: String): String? {
        val trimmed = typed.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length > MAX_LENGTH) return null
        if (trimmed.any { it.code > ASCII_LIMIT || it.isWhitespace() || it.isISOControl() }) return null
        val split = trimmed.indexOf("://")
        if (split < 0) return null
        if (!isHttpScheme(trimmed.substring(0, split))) return null
        val rest = trimmed.substring(split + 3)
        if (rest.any { it == '@' || it == '?' || it == '#' }) return null
        val slash = rest.indexOf('/')
        val authority = if (slash < 0) rest else rest.substring(0, slash)
        val path = if (slash < 0) "" else rest.substring(slash)
        if (!isValidAuthority(authority)) return null
        if (!isValidPath(path)) return null
        return trimmed
    }

    /** The most addresses the stored list may hold. */
    private const val MAX_ENTRIES = 3

    /**
     * The stored list for [raw], in order, or an empty list when it is refused.
     *
     * The order is probe priority: entry 1 is tried first. Each entry is the
     * trimmed text [accepted] keeps; a trailing entry that is BLANK is not an
     * entry (a person who cleared entry 2 has a one-entry list) and is dropped.
     * Nothing else is ever dropped: a non-blank entry the rule refuses refuses
     * the WHOLE list, trailing or not, because a typed text must never vanish
     * silently. A list is refused whole — answered as empty — when it has more
     * than [MAX_ENTRIES] entries, when any entry is blank or refused, or when two
     * entries name the same address. An empty [raw] is the blank install and
     * stays empty.
     */
    fun acceptedList(raw: List<String?>): List<String> {
        val kept = raw
            .map { it?.trim().orEmpty() }
            .dropLastWhile { it.isEmpty() }
        if (kept.isEmpty()) return emptyList()
        if (kept.size > MAX_ENTRIES) return emptyList()
        if (kept.any { it.isEmpty() || accepted(it) == null }) return emptyList()
        if (kept.toSet().size != kept.size) return emptyList()
        return kept
    }

    /**
     * True only for a stored address that the rule accepts and whose scheme is http.
     * The accepted text is checked, so a refused text is never plain http, and the
     * scheme cut and compared the same way as in [accepted].
     */
    fun isPlainHttp(stored: String): Boolean {
        val value = accepted(stored) ?: return false
        if (value.isEmpty()) return false
        val split = value.indexOf("://")
        if (split < 0) return false
        val scheme = value.substring(0, split)
        return isHttpScheme(scheme) && scheme.lowercase() == "http"
    }

    /**
     * True when the host of the stored address is one a private network or a VPN uses: localhost, a
     * loopback, link-local, RFC 1918 (10/8, 172.16/12, 192.168/16) or carrier-grade NAT (100.64/10)
     * IPv4 address. Any other name, and any address that does not parse, is a public host. This is read only to
     * choose the words under a plain http row; it never decides whether an address is stored.
     */
    fun isPrivateHost(stored: String): Boolean {
        val value = accepted(stored) ?: return false
        val split = value.indexOf("://")
        if (split < 0) return false
        val authority = value.substring(split + 3).substringBefore('/')
        val host = if (authority.contains(':')) authority.substringBeforeLast(':') else authority
        if (host.equals("localhost", ignoreCase = true)) return true
        val octets = host.split('.').map { it.toIntOrNull() ?: return false }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        val (a, b) = octets[0] to octets[1]
        return a == 10 ||
            a == 127 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }

    /** True for the text http or https in any ASCII letter case. */
    private fun isHttpScheme(scheme: String): Boolean {
        val lower = scheme.lowercase()
        return lower == "http" || lower == "https"
    }

    /** A host of letters, digits, dot, dash and underscore, then an optional port after the last colon. */
    private fun isValidAuthority(authority: String): Boolean {
        if (authority.isEmpty() || authority.contains('[') || authority.contains(']')) return false
        val colon = authority.lastIndexOf(':')
        val host = if (colon < 0) authority else authority.substring(0, colon)
        if (colon >= 0 && !isValidPort(authority.substring(colon + 1))) return false
        return host.isNotEmpty() && host.all { isHostCharacter(it) }
    }

    /** One to five digits, with a value from 1 to the highest port. */
    private fun isValidPort(port: String): Boolean =
        port.length in 1..MAX_PORT_DIGITS && port.all { it in '0'..'9' } && port.toInt() in 1..MAX_PORT

    private fun isHostCharacter(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '-' || c == '_'

    /**
     * An empty path is valid. Otherwise one trailing slash is dropped, and then no segment after the
     * first slash may be empty, a single dot or two dots.
     */
    private fun isValidPath(path: String): Boolean {
        val body = path.removeSuffix("/")
        if (body.isEmpty()) return true
        return body.substring(1).split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}
