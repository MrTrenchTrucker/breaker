package dev.breaker.dictation.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The address rule as the app gets it: an address the settings field would store comes back in that form, and
 * blank text is no address. The rule itself is tested in ServerAddressEntryTest.
 */
class AcceptServerAddressTest {

    @Test
    fun `an address the settings field stores comes back trimmed`() {
        assertEquals("https://box.example/api", acceptServerAddress(" https://box.example/api\n"))
        assertEquals("http://192.0.2.20:8080", acceptServerAddress("http://192.0.2.20:8080"))
    }

    @Test
    fun `blank text is no address`() {
        for (blank in listOf("", "   ", "\t \n")) assertNull("a blank text was taken as an address", acceptServerAddress(blank))
    }

    @Test
    fun `an address the settings field refuses is refused`() {
        for (refused in listOf("box.example", "ftp://box.example", "https://user@box.example", "https://box.example/?q=1")) {
            assertNull("accepted: $refused", acceptServerAddress(refused))
        }
    }
}
