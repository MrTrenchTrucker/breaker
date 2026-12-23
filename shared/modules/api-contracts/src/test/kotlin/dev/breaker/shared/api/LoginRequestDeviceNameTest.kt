package dev.breaker.shared.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * The optional device name of LoginRequest, checked as sent: at most 64 code points before trimming, no ISO
 * control character, no unpaired surrogate, and at least one character that is not whitespace. The same
 * vectors as the server's login tests, so the two rules agree.
 */
class LoginRequestDeviceNameTest {

    private val username = "alice"
    private val verifier = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    @Test
    fun `LoginRequest without a device name keeps a null name`() {
        val request = LoginRequest(username, verifier)
        assertNull(request.deviceName)
    }

    @Test
    fun `LoginRequest accepts a null device name`() {
        val request = LoginRequest(username, verifier, deviceName = null)
        assertNull(request.deviceName)
    }

    @Test
    fun `LoginRequest accepts a device name of 64 code points`() {
        val name = "a".repeat(64)
        assertEquals(name, LoginRequest(username, verifier, deviceName = name).deviceName)
    }

    @Test
    fun `LoginRequest counts code points, so 64 emoji are accepted`() {
        val name = "\uD83D\uDE00".repeat(64)
        assertEquals(name, LoginRequest(username, verifier, deviceName = name).deviceName)
    }

    @Test
    fun `LoginRequest refuses a device name of 65 code points`() {
        refused("a".repeat(65))
    }

    @Test
    fun `LoginRequest refuses 65 raw code points with a space at one edge`() {
        refused(" " + "a".repeat(64))
    }

    @Test
    fun `LoginRequest refuses 1000 leading spaces before a name`() {
        refused(" ".repeat(1000) + "Pixel")
    }

    @Test
    fun `LoginRequest refuses an empty device name`() {
        refused("")
    }

    @Test
    fun `LoginRequest refuses a leading unit separator`() {
        refused("\u001fPixel")
    }

    @Test
    fun `LoginRequest refuses a trailing unit separator`() {
        refused("Pixel\u001f")
    }

    @Test
    fun `LoginRequest refuses a leading tab`() {
        refused("\tPixel")
    }

    @Test
    fun `LoginRequest refuses a trailing newline`() {
        refused("Pixel\n")
    }

    @Test
    fun `LoginRequest refuses a control character`() {
        refused("Pixel\u00018")
    }

    @Test
    fun `LoginRequest refuses a lone surrogate`() {
        refused("Pixel\uD800")
    }

    @Test
    fun `LoginRequest refuses a blank device name of spaces`() {
        refused("   ")
    }

    @Test
    fun `LoginRequest accepts 64 raw code points with a space at each edge`() {
        val name = " " + "a".repeat(62) + " "
        assertEquals(name, LoginRequest(username, verifier, deviceName = name).deviceName)
    }

    private fun refused(name: String) {
        try {
            LoginRequest(username, verifier, deviceName = name)
            fail("a device name of this kind must be refused")
        } catch (expected: IllegalArgumentException) {
            // the init block refuses it
        }
    }
}
