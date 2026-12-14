package dev.breaker.server.syncapi.accounts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The key of a route that counts IPv6 addresses by network (networkKey): the first 64 bits, or the text unchanged.
class NetworkKeyTest {

    @Test
    fun `an IPv6 address becomes its first 64 bits written as four lower case groups`() {
        assertEquals("2001:db8:0:1::/64", networkKey("2001:db8:0:1:aaaa:bbbb:cccc:dddd"))
    }

    @Test
    fun `two addresses inside one network share one key and another network has another`() {
        assertEquals("sync-api: first address", "2001:db8:0:1::/64", networkKey("2001:db8:0:1::1"))
        assertEquals("sync-api: last address", "2001:db8:0:1::/64", networkKey("2001:db8:0:1:ffff:ffff:ffff:ffff"))
        assertEquals("sync-api: another network", "2001:db8:0:2::/64", networkKey("2001:db8:0:2::1"))
    }

    @Test
    fun `leading zeros and upper case do not change the key and an all zero prefix is written in full`() {
        assertEquals("2001:db8:0:1::/64", networkKey("2001:0DB8:0000:0001::1"))
        assertEquals("0:0:0:0::/64", networkKey("::1"))
    }

    @Test
    fun `an IPv4 literal and an IPv4-mapped address are returned as they are`() {
        assertEquals("203.0.113.9", networkKey("203.0.113.9"))
        assertEquals("::ffff:cb00:7109", networkKey("::ffff:cb00:7109"))
    }

    @Test
    fun `text that is not an IP literal is returned as it is`() {
        for (text in listOf("", "a", "not-an-address", "fe80::1%eth0", "2001:db8::1/64")) {
            assertEquals("sync-api: returned as it is: $text", text, networkKey(text))
        }
    }

    @Test
    fun `a network key is never the key of a single address`() {
        val input = "2001:db8:0:1::1"
        val key = networkKey(input)
        assertTrue("sync-api: the network key holds a slash: $key", key.contains("/"))
        assertNotEquals("sync-api: the network key differs from the address", input, key)
    }
}
