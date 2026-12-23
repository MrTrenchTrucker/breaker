package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.DeviceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DevicesTextsTest {

    @Test
    fun `the title reads Devices`() {
        assertEquals("Devices", DevicesTexts.TITLE)
    }

    @Test
    fun `the row words read as the settled words give them`() {
        assertEquals("Last seen ", DevicesTexts.LAST_SEEN_PREFIX)
        assertEquals("This phone", DevicesTexts.THIS_PHONE)
        assertEquals("Sign out", DevicesTexts.SIGN_OUT)
        assertEquals("Sign out all other devices", DevicesTexts.SIGN_OUT_OTHERS)
    }

    @Test
    fun `a row with a created text shows the created words before the text`() {
        assertEquals("Signed in on ", DevicesTexts.CREATED_PREFIX)
        val item = DeviceItem(id = 1L, name = null, lastSeenText = "1 Dec 2026", thisPhone = false, createdText = "2 Dec 2026")
        assertEquals("Signed in on 2 Dec 2026", createdLineOf(item))
    }

    @Test
    fun `a row without a created text has no created line`() {
        val absent = DeviceItem(id = 1L, name = null, lastSeenText = "1 Dec 2026", thisPhone = false)
        assertNull(createdLineOf(absent))
        assertNull(createdLineOf(absent.copy(createdText = "")))
    }

    @Test
    fun `the busy and done lines read as the settled words give them`() {
        assertEquals("Signing out.", DevicesTexts.BUSY)
        assertEquals("That device is signed out.", DevicesTexts.DONE_ONE)
        assertEquals("Your other devices are signed out.", DevicesTexts.DONE_OTHERS)
    }

    @Test
    fun `the hint and the empty line read as the settled words give them`() {
        assertEquals(
            "A device you sign out keeps what it already stored on it. Changing your password also signs out your other devices.",
            DevicesTexts.HINT,
        )
        assertEquals("No other device is signed in.", DevicesTexts.EMPTY)
    }
}
