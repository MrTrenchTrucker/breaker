package dev.breaker.server.whisper.worker

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class AddressRuleTest {

    private fun assertRefused(vararg literals: String) {
        for (text in literals) {
            assertTrue("whisper-server: $text must be refused", isRefusedAddress(InetAddress.ofLiteral(text)))
        }
    }

    private fun assertAllowed(vararg literals: String) {
        for (text in literals) {
            assertFalse("whisper-server: $text must be allowed", isRefusedAddress(InetAddress.ofLiteral(text)))
        }
    }

    /** The IPv4-mapped form as a true 16-byte address; InetAddress would turn it into a 4-byte one. */
    private fun mapped(vararg quad: Int): InetAddress {
        val raw = ByteArray(16)
        raw[10] = 0xFF.toByte()
        raw[11] = 0xFF.toByte()
        for (i in 0..3) raw[12 + i] = quad[i].toByte()
        val address = Inet6Address.getByAddress("mapped.test", raw, 0)
        assertEquals("whisper-server: the mapped address keeps its 16 bytes", 16, address.address.size)
        return address
    }

    @Test
    fun `IPv4 link-local and zero-network addresses are refused`() {
        assertRefused("169.254.0.0", "169.254.169.254", "169.254.255.255", "0.0.0.0", "0.255.255.255")
    }

    @Test
    fun `IPv6 link-local and unspecified addresses are refused`() {
        assertRefused("fe80::1", "febf:ffff::1", "::")
    }

    @Test
    fun `IPv6 forms that embed a refused IPv4 address are refused`() {
        assertRefused(
            "::ffff:169.254.169.254", "::ffff:0.0.0.1",
            "::169.254.169.254", "::0.0.0.2", "64:ff9b::a9fe:a9fe", "64:ff9b::0.0.0.1",
        )
        assertTrue("whisper-server: mapped 169.254.169.254 must be refused", isRefusedAddress(mapped(169, 254, 169, 254)))
        assertTrue("whisper-server: mapped 0.1.2.3 must be refused", isRefusedAddress(mapped(0, 1, 2, 3)))
    }

    @Test
    fun `loopback and private addresses are allowed`() {
        assertAllowed("127.0.0.1", "::1", "::ffff:127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "fd00::1")
        assertFalse("whisper-server: mapped 127.0.0.1 must be allowed", isRefusedAddress(mapped(127, 0, 0, 1)))
    }

    @Test
    fun `the neighbours of the refused ranges are allowed`() {
        assertAllowed("1.0.0.0", "169.253.255.255", "169.255.0.0", "168.254.1.1", "fec0::1", "fe7f::1", "64:ff9b::a00:1")
    }

    @Test
    fun `a literal host the rule refuses is refused in a URL`() {
        for (host in listOf("169.254.1.1", "0.1.2.3", "2851995905", "[fe80::1]", "[::]", "[::ffff:169.254.1.1]")) {
            assertTrue("whisper-server: http://$host must be refused", refusesLiteralHost(URI.create("http://$host:8000/v1")))
        }
    }

    @Test
    fun `an allowed literal and every name pass the check of literals`() {
        for (host in listOf("127.0.0.1", "10.1.2.3", "[::1]", "[fd00::1]", "speech-line.test", "localhost")) {
            assertFalse("whisper-server: http://$host must pass", refusesLiteralHost(URI.create("http://$host:8000/v1")))
        }
    }
}
