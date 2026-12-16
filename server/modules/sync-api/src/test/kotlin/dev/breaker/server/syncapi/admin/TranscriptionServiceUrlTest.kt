package dev.breaker.server.syncapi.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure base URL check the admin route uses before it stores or probes a URL. */
class TranscriptionServiceUrlTest {

    @Test
    fun `a plain https url and a url with a path slash are accepted`() {
        for (good in listOf("https://example.com", "http://example.com/")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `an upper case or mixed case scheme is accepted`() {
        for (good in listOf("HTTP://example.com", "Https://example.com")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `the lowest and highest port are accepted`() {
        for (good in listOf("http://example.com:1", "http://example.com:65535")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a port outside one to 65535 or that is not ASCII digits is refused`() {
        for (bad in listOf(
            "http://example.com:0",
            "http://example.com:65536",
            "http://example.com:",
            "http://example.com:+80",
            "http://example.com:-1",
            "http://example.com:\uFF18\uFF10"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a bracketed IPv6 literal is accepted when well formed and refused when not`() {
        for (good in listOf("http://[::1]:8080", "http://[2001:db8::10]")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
        for (bad in listOf("http://[::1", "http://[]", "http://[]:80", "http://[gg]")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a missing scheme or an empty or unusable authority is refused`() {
        for (bad in listOf(
            "ftp://example.com",
            "example.com",
            "//example.com",
            "http:/example.com",
            "http://",
            "http:///path",
            "http://:8080",
            "https://"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `userinfo in the authority is refused`() {
        for (bad in listOf("http://user:secret@example.com", "http://user@example.com")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a query and a fragment are refused`() {
        for (bad in listOf("http://example.com/?k=v", "http://example.com/#x", "http://example.com?")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a host with a trailing dot is refused while the bare host is accepted`() {
        assertFalse("expected refusal of the trailing dot", isAcceptableServiceBaseUrl("http://example.com."))
        assertTrue("expected acceptance of the bare host", isAcceptableServiceBaseUrl("http://example.com"))
    }

    @Test
    fun `a non ASCII host and control characters are refused`() {
        for (bad in listOf(
            "http://exampl\u00E9.com",
            "http://exa mple.com",
            "http://example.com\t",
            "http://example.com\u007F"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `the length limit accepts the exact maximum and refuses one character more`() {
        assertEquals("the limit constant is 2048", 2048, MAX_SERVICE_URL_LENGTH)
        val base = "https://example.com/"
        val exact = base + "a".repeat(MAX_SERVICE_URL_LENGTH - base.length)
        assertEquals("the exact text has the limit length", 2048, exact.length)
        assertTrue("expected acceptance at the limit", isAcceptableServiceBaseUrl(exact))
        val over = base + "a".repeat(MAX_SERVICE_URL_LENGTH - base.length + 1)
        assertEquals("the over text is one character over", 2049, over.length)
        assertFalse("expected refusal one character over the limit", isAcceptableServiceBaseUrl(over))
    }

    @Test
    fun `an empty text and a leading space are refused`() {
        assertFalse("expected refusal of the empty text", isAcceptableServiceBaseUrl(""))
        assertFalse("expected refusal of a leading space", isAcceptableServiceBaseUrl(" https://example.com"))
    }

    // The address range rule is pending a project decision; if it removes one of these addresses this test changes.
    @Test
    fun `a Docker service name and an IPv4 address are accepted`() {
        for (good in listOf("http://whisper-server:8080", "http://10.0.0.5:8080")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a host with a character outside the label charset is refused`() {
        for (bad in listOf(
            "http://127.0.0.1\\.evil.com",
            "http://a%2eb.com",
            "http://ex\$ample.com",
            "http://a!b.com",
            "http://a,b.com"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `host labels enforce the length and edge underscore rules`() {
        for (bad in listOf(
            "http://a..b",
            "http://.a",
            "http://" + "a".repeat(64) + ".com",
            "http://_a.com",
            "http://a_.com"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
        for (good in listOf(
            "http://" + "a".repeat(63) + ".com",
            "http://a_b.example",
            "http://whisper_server:8080",
            "http://a-b.c1.example"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a dotted quad in the link-local range is refused`() {
        for (bad in listOf(
            "http://169.254.169.254/",
            "https://169.254.169.254",
            "http://169.254.0.1:8080",
            "http://169.254.255.255"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a dotted quad in the zero network is refused`() {
        for (bad in listOf("http://0.0.0.0", "http://0.0.0.0:80", "http://0.1.2.3")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a bracketed IPv6 literal in the fe80 to febf range is refused in any letter case`() {
        for (bad in listOf("http://[fe80::1]", "http://[FE80::1]:8080", "http://[febf::1]", "http://[fe80::]")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `the unspecified IPv6 address is refused in every spelling`() {
        for (bad in listOf("http://[::]", "http://[0:0:0:0:0:0:0:0]", "http://[0::0]")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `the addresses just outside the refused ranges are accepted`() {
        for (good in listOf(
            "http://169.253.1.1",
            "http://169.255.1.1",
            "http://1.0.0.1",
            "http://[fec0::1]",
            "http://[fe7f::1]",
            "http://[ff02::1]"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `private loopback and name hosts stay accepted with and without a port`() {
        for (good in listOf(
            "http://10.0.0.5",
            "http://10.0.0.5:8080",
            "http://127.0.0.1",
            "http://127.0.0.1:8080",
            "http://172.16.1.20",
            "http://172.16.1.20:8080",
            "http://[::1]",
            "http://[::1]:8080",
            "http://whisper_server",
            "http://whisper_server:8080",
            "http://example.com",
            "http://example.com:8080",
            "http://10.0.0.5.nip.io",
            "http://10.0.0.5.nip.io:8080"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a name host whose last label is all digits or starts with 0x is refused`() {
        for (bad in listOf(
            "http://2852039166",
            "http://0xa9fea9fe",
            "http://0XA9FEA9FE",
            "http://169.254.43518",
            "http://1.2.3.4.5",
            "http://10.1",
            "http://0x7f.1",
            "http://example.0x10"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a name host whose last label has a letter stays accepted`() {
        for (good in listOf("http://a1.b2", "http://example.com1x")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a dotted quad with a multi digit label that starts with zero is refused`() {
        for (bad in listOf("http://0251.0376.0251.0376", "http://010.0.0.1", "http://10.0.0.05")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a dotted quad with single zero labels stays accepted`() {
        for (good in listOf("http://10.0.0.5", "http://172.16.0.1")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a label that starts or ends with a dash is refused`() {
        for (bad in listOf("http://-a.com", "http://a-.com", "http://a.-b.com", "http://a.b-.com")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a dash or an underscore inside a label stays accepted`() {
        for (good in listOf("http://a-b.example", "http://a_b.example")) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `a bracketed host with fewer than two colons is refused`() {
        for (bad in listOf("http://[169.254.169.254]", "http://[1.2.3.4]", "http://[abcd]")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a bracketed IPv6 literal with two or more colons stays accepted`() {
        for (good in listOf(
            "http://[::1]",
            "http://[::1]:8080",
            "http://[2001:db8::10]",
            "http://[fec0::1]",
            "http://[ff02::1]"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `an IPv4 link-local address inside an IPv6 literal is refused in every embedded form`() {
        for (bad in listOf(
            "http://[::ffff:169.254.169.254]",
            "http://[::FFFF:169.254.1.1]",
            "http://[0:0:0:0:0:ffff:169.254.169.254]",
            "http://[::ffff:a9fe:a9fe]",
            "http://[::ffff:A9FE:1]",
            "http://[::169.254.169.254]",
            "http://[::a9fe:a9fe]",
            "http://[64:ff9b::169.254.169.254]"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `an IPv4 zero network address inside an IPv6 literal is refused`() {
        for (bad in listOf(
            "http://[::ffff:0.1.2.3]",
            "http://[::0.1.2.3]",
            "http://[::ffff:0:1]",
            "http://[::ffff:00ff:1]"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `an IPv4 link-local dotted tail is refused at any position in an IPv6 literal`() {
        for (bad in listOf("http://[2001:db8::169.254.1.1]", "http://[1:2:3:4:5:6:169.254.1.1]")) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `the addresses next to the link-local and zero ranges stay accepted inside a mapped IPv6 literal`() {
        for (good in listOf(
            "http://[::ffff:169.253.1.1]",
            "http://[::ffff:169.255.1.1]",
            "http://[::ffff:a9fd:101]",
            "http://[::ffff:a9ff:101]",
            "http://[::ffff:1.0.0.1]",
            "http://[::ffff:100:1]"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `private and loopback addresses inside an IPv6 literal stay accepted`() {
        for (good in listOf(
            "http://[::ffff:10.0.0.5]",
            "http://[::ffff:127.0.0.1]",
            "http://[::ffff:172.16.1.20]",
            "http://[::ffff:a00:5]",
            "http://[::ffff:7f00:1]",
            "http://[::1]"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }

    @Test
    fun `an IPv6 literal that cannot be parsed or has a leading zero in its dotted tail is refused`() {
        for (bad in listOf(
            "http://[::ffff:1.2.3]",
            "http://[::ffff:1.2.3.4.5]",
            "http://[1:2:3:4:5:6:7:8:9]",
            "http://[::1::2]",
            "http://[12345::1]",
            "http://[::ffff:256.1.1.1]",
            "http://[::ffff:010.0.0.1]"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `the link-local and unspecified IPv6 refusals still hold with a dotted tail or a zero spelling`() {
        for (bad in listOf(
            "http://[fe80::ffff:1.2.3.4]",
            "http://[0::0]",
            "http://[0:0:0:0:0:0:0:0]",
            "http://[0::0.0.0.0]"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
    }

    @Test
    fun `a NAT64 literal written in hex groups is refused when it embeds a link-local or zero-network address`() {
        for (bad in listOf(
            "http://[64:ff9b::a9fe:a9fe]",
            "http://[64:ff9b::a9fe:a9fe]:8080",
            "http://[0064:ff9b:0:0:0:0:a9fe:1]",
            "http://[64:ff9b::1]"
        )) {
            assertFalse("expected refusal of $bad", isAcceptableServiceBaseUrl(bad))
        }
        for (good in listOf(
            "http://[64:ff9b::a00:5]",
            "http://[64:ff9b::c0a8:114]:8080"
        )) {
            assertTrue("expected acceptance of $good", isAcceptableServiceBaseUrl(good))
        }
    }
}
