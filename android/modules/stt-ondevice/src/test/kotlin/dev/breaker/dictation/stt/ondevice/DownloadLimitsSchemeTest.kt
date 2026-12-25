package dev.breaker.dictation.stt.ondevice

import java.net.URI
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scheme-only tests for [isHttpsScheme] and [DownloadLimits.isAllowed] -- the https
 * look-alike guard.
 *
 * The scheme word must be plain ASCII "https" (length 5, case-insensitive). A
 * long-s look-alike such as "http\u017F" (U+017F uppercases to S) must be refused,
 * while "HTTPS" and "https" are accepted.
 *
 * On the BASE code (before the isHttpsScheme helper existed) these tests do not
 * compile; after the fix they are GREEN.
 */
class DownloadLimitsSchemeTest {

    private val limits = DownloadLimits()

    // ---------- isHttpsScheme directly ----------

    @Test
    fun `the long-s https look-alike scheme is refused`() {
        // \u017F (long s) uppercases to S, so a case-insensitive equals would
        // wrongly accept it. isHttpsScheme rejects it outright.
        assertFalse("isHttpsScheme must refuse a long-s look-alike", isHttpsScheme("http\u017F"))
    }

    @Test
    fun `a real https scheme is accepted in any ASCII case`() {
        assertTrue("isHttpsScheme accepts lowercase", isHttpsScheme("https"))
        assertTrue("isHttpsScheme accepts uppercase", isHttpsScheme("HTTPS"))
        assertTrue("isHttpsScheme accepts mixed case", isHttpsScheme("Https"))
    }

    @Test
    fun `a scheme that is not exactly https is refused`() {
        assertFalse("isHttpsScheme refuses http", isHttpsScheme("http"))
        assertFalse("isHttpsScheme refuses httpss", isHttpsScheme("httpss"))
        assertFalse("isHttpsScheme refuses ftp", isHttpsScheme("ftp"))
    }

    // ---------- isAllowed through DownloadLimits (mirrors DownloadPolicyContractTest) ----------

    @Test
    fun `an upper-case HTTPS scheme is accepted as the first request`() {
        assertTrue(
            "policy: upper-case HTTPS on the first hop",
            limits.isAllowed(URI("HTTPS://api.github.com/x"), 0),
        )
    }

    @Test
    fun `a plain http scheme on a first-hop host is refused`() {
        assertFalse(
            "policy: http must be refused even on an allowed host",
            limits.isAllowed(URI("http://api.github.com/x"), 0),
        )
    }

    // ---------- isServerAddress: plain http only on the user's own plain http server ----------

    private fun onServer(url: String, origin: String?): Boolean = limits.isServerAddress(URI(url), origin)

    @Test
    fun `plain http is accepted only for a server that is plain http itself`() {
        assertTrue("http server, http address", onServer("http://box.example:8445/x", "http://box.example:8445"))
        assertTrue("https server, https address", onServer("https://box.example:8445/x", "https://box.example:8445"))
        assertTrue("the letter case of the scheme does not count", onServer("HTTP://box.example/x", "http://box.example"))
        assertFalse("https server, http address", onServer("http://box.example:8445/x", "https://box.example:8445"))
        assertFalse("http server, https address", onServer("https://box.example:8445/x", "http://box.example:8445"))
        assertFalse("no other scheme", onServer("ftp://box.example/x", "ftp://box.example"))
    }

    @Test
    fun `the host and the port decide, and nothing else of the address`() {
        val same = mapOf(
            "http://BOX.example:8445/x" to "http://box.EXAMPLE:8445",
            "http://box.example:80/x" to "http://box.example",
            "https://box.example/x" to "https://box.example:443",
            "http://my_box:8445/x" to "http://my_box:8445",
            "http://[2001:db8::1]:8445/x" to "http://[2001:db8::1]:8445",
            "http://box.example:8445/v1/x?y=1" to "http://box.example:8445/breaker/",
        )
        for ((url, origin) in same) assertTrue("$url is on $origin", onServer(url, origin))
        val other = listOf(
            "http://box.example:8446/x", "http://box.example/x", "http://box.example.evil.example:8445/x", "http://evilbox.example:8445/x",
            "http://box:8445/x", "http://user@box.example:8445/x", "http://box.example:8445@evil.example/x", "http:///x", "http:x", "//box.example:8445/x",
        )
        for (url in other) assertFalse("$url is not on the server", onServer(url, "http://box.example:8445"))
    }

    @Test
    fun `no address is on a server that is not set or not usable`() {
        for (origin in listOf(null, "", " ", "box.example", "http://", "http://user@box.example", "http://box.example:0", "http://box.example:99999", "http://box.example:x", "not a url")) {
            assertFalse("origin '$origin'", onServer("http://box.example/x", origin))
        }
        assertFalse("two addresses without a host are not the same server", onServer("http:/x", "http:/x"))
    }
}
