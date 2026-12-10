package dev.breaker.dictation.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The server wait setting: its default and its bounds, checked where the setting is built. */
class ServerWaitSecondsTest {

    @Test
    fun `the default server wait is ten seconds`() {
        assertEquals(10, AppSettings().serverWaitSeconds)
        assertEquals(10, DEFAULT_SERVER_WAIT_SECONDS)
    }

    @Test
    fun `the server wait bounds are three and sixty seconds`() {
        assertEquals(3, MIN_SERVER_WAIT_SECONDS)
        assertEquals(60, MAX_SERVER_WAIT_SECONDS)
    }

    @Test
    fun `three and sixty seconds are accepted as they are`() {
        assertEquals(3, AppSettings(serverWaitSeconds = 3).serverWaitSeconds)
        assertEquals(60, AppSettings(serverWaitSeconds = 60).serverWaitSeconds)
    }

    @Test
    fun `two and sixty one seconds are refused`() {
        assertThrows(IllegalArgumentException::class.java) { AppSettings(serverWaitSeconds = 2) }
        assertThrows(IllegalArgumentException::class.java) { AppSettings(serverWaitSeconds = 61) }
    }
}
