package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.KitLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure rules behind the server rows: which plain-http words a row shows (private or VPN host versus
 * public host) and which button kit each row role takes (Add and Move the raised green, Remove the danger
 * red). One test per branch, so a broken branch names itself.
 */
internal class ServerRowPresentationTest {

    // ---- private or VPN hosts: the neutral help line (ADR-034 is the admin's choice; a VPN is private) ----

    @Test
    fun `localhost is a private host`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://localhost:18300"))
    }

    @Test
    fun `a loopback address is a private host`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://127.0.0.1:18300"))
    }

    @Test
    fun `an RFC 1918 ten dot address is a private host`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://10.0.0.5:18300"))
    }

    @Test
    fun `an RFC 1918 172 dot 16 to 31 address is a private host and 172 dot 32 is not`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://172.16.0.1"))
        assertTrue(ServerAddressEntry.isPrivateHost("http://172.31.255.1"))
        assertFalse(ServerAddressEntry.isPrivateHost("http://172.32.0.1"))
    }

    @Test
    fun `an RFC 1918 192 dot 168 address is a private host`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://172.16.0.9:8000"))
    }

    @Test
    fun `a link-local 169 dot 254 address is a private host`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://169.254.10.20"))
    }

    @Test
    fun `a carrier-grade NAT 100 dot 64 to 127 address is a private host and 100 dot 128 is not`() {
        assertTrue(ServerAddressEntry.isPrivateHost("http://100.64.0.1"))
        assertTrue(ServerAddressEntry.isPrivateHost("http://100.127.255.1"))
        assertFalse(ServerAddressEntry.isPrivateHost("http://100.128.0.1"))
    }

    // ---- public hosts: the warning line ----

    @Test
    fun `a public name is a public host`() {
        assertFalse(ServerAddressEntry.isPrivateHost("http://box.example"))
    }

    @Test
    fun `a public IPv4 address is a public host`() {
        assertFalse(ServerAddressEntry.isPrivateHost("http://8.8.8.8"))
    }

    @Test
    fun `a text that does not parse as an address is a public host`() {
        assertFalse(ServerAddressEntry.isPrivateHost("http://999.1.1.1"))
        assertFalse(ServerAddressEntry.isPrivateHost("no scheme here"))
    }

    // ---- the button kit each row role takes ----

    @Test
    fun `the add button is the primary raised green`() {
        assertEquals(KitLook.RAISED, serverRowKit(ServerRowRole.ADD))
    }

    @Test
    fun `the remove button is the destructive red`() {
        assertEquals(KitLook.DANGER, serverRowKit(ServerRowRole.REMOVE))
    }

    @Test
    fun `the move buttons are the raised look, the same as the add control`() {
        assertEquals(KitLook.RAISED, serverRowKit(ServerRowRole.MOVE))
    }

}
