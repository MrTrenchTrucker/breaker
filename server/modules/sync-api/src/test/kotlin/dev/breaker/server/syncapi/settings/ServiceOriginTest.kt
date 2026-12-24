package dev.breaker.server.syncapi.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The compare rule for two service addresses and the mark that is made from it. */
internal class ServiceOriginTest {

    @Test
    fun `another spelling or another path is the same server`() {
        val pairs = listOf(
            "http://host" to "HTTP://HOST:80/",
            "https://example.com/v1" to "https://EXAMPLE.com:443/other/path",
            "http://whisper_server:8000/x" to "http://whisper_server:8000",
            "http://[FD00::1]:80" to "http://[fd00::1]/v1",
            "http://host:080" to "http://host",
        )
        for ((a, b) in pairs) {
            assertTrue("sync-api: $a and $b", sameServiceOrigin(a, b))
            assertTrue("sync-api: $b and $a", sameServiceOrigin(b, a))
            assertEquals("sync-api: one mark for $a and $b", serviceMark(a, "k"), serviceMark(b, "k"))
        }
    }

    @Test
    fun `another scheme, host or port is another server`() {
        val pairs = listOf(
            "http://host" to "https://host",
            "http://host:443" to "https://host:443",
            "http://a.example" to "http://b.example",
            "http://example.com" to "http://example.com.evil.example",
            "http://host:8000" to "http://host:8001",
            "http://host" to "http://host:8080",
            "http://[fd00::1]" to "http://[fd00::2]",
        )
        for ((a, b) in pairs) {
            assertFalse("sync-api: $a and $b", sameServiceOrigin(a, b))
            assertNotEquals("sync-api: two marks for $a and $b", serviceMark(a, "k"), serviceMark(b, "k"))
        }
    }

    @Test
    fun `a text that cannot be read is not the same server, not even as itself`() {
        val unreadable = listOf(
            "", "example.com", "ftp://example.com", "http://", "http:///v1", "http://:80", "http://host:",
            "http://host:0", "http://host:65536", "http://host:99999999999", "http://host:8x", "http://host:+80",
            "http://user@host", "http://host?x", "http://host#x", "http://ho st", "http://[::1", "http://[::1]x",
        )
        for (text in unreadable) {
            assertFalse("sync-api: '$text'", sameServiceOrigin(text, text))
        }
    }

    @Test
    fun `another key or no key is another mark`() {
        val marks = listOf("key-of-a", "key-of-b", "KEY-OF-A", null).map { serviceMark("http://a.example:8000", it) }
        assertEquals("sync-api: $marks", 4, marks.toSet().size)
    }

    // Known answers, computed outside this code: the first 8 bytes of SHA-256 of scheme://host:port, a line break
    // and the key, with the top bit cleared.
    @Test
    fun `the mark is the number computed outside this code`() {
        assertEquals("sync-api: http://host:80", 43288346183030L, serviceMark("HTTP://Host", null))
        assertEquals("sync-api: https://example.com:443", 5134417968413671384L, serviceMark("https://example.com/v1", "k1"))
        assertEquals("sync-api: http://a.example:8000", 3604350748016209813L, serviceMark("http://a.example:8000", "key-of-a"))
    }

    @Test
    fun `the mark is never negative, also where the digest starts with a set bit`() {
        assertEquals("sync-api: a digest with a set top bit", 303786728202103458L, serviceMark("http://b.example:8000", "key-of-a"))
        for (n in 1..200) {
            assertTrue("sync-api: host$n", serviceMark("http://host$n", null) >= 0L)
        }
    }
}
