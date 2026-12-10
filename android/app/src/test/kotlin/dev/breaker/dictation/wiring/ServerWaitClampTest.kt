package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DEFAULT_SERVER_WAIT_SECONDS
import org.junit.Assert.assertEquals
import org.junit.Test

/** The one clamp of the server wait lives in serverTargetOf: 3..60 seconds, the default when none is given. */
class ServerWaitClampTest {

    private fun waitOf(value: Int): Int? =
        serverTargetOf({ null }, { "https://saved.test" }, { value }).waitSeconds

    @Test
    fun `three and sixty seconds pass through unchanged`() {
        assertEquals(3, waitOf(3))
        assertEquals(60, waitOf(60))
    }

    @Test
    fun `two seconds clamp up to three and sixty one clamp down to sixty`() {
        assertEquals(3, waitOf(2))
        assertEquals(60, waitOf(61))
    }

    @Test
    fun `the pure clamp gives the same answers at the edges`() {
        assertEquals(3, clampedServerWait(3))
        assertEquals(60, clampedServerWait(60))
        assertEquals(3, clampedServerWait(2))
        assertEquals(60, clampedServerWait(61))
    }

    @Test
    fun `no wait given means the default of ten seconds`() {
        assertEquals(DEFAULT_SERVER_WAIT_SECONDS, serverTargetOf({ null }, { "https://saved.test" }).waitSeconds)
        assertEquals(10, serverTargetOf({ null }, { "https://saved.test" }).waitSeconds)
    }

    @Test
    fun `the wait is read again on every call`() {
        var wait = 5
        val provider = { wait }
        assertEquals(5, serverTargetOf({ null }, { "https://saved.test" }, provider).waitSeconds)
        wait = 45
        assertEquals(45, serverTargetOf({ null }, { "https://saved.test" }, provider).waitSeconds)
    }
}
