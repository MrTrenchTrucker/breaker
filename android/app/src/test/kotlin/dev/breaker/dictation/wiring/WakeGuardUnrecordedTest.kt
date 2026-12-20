package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeGuardUnrecordedTest : WakeGuardFixture() {

    @Test
    fun `two quick launches with no exit record do not turn voice off`() {
        exitVerdict = PreviousExit.Unrecorded("no record of the previous launch")
        assertFalse(start())
        assertFalse(start())
        assertFalse(start())
        assertEquals(0, offCalls)
    }

    @Test
    fun `two quick launches with a failing exit lookup do not turn voice off`() {
        exitError = IllegalStateException("lookup failed")
        assertFalse(start())
        assertFalse(start())
        assertFalse(start())
        assertEquals(0, offCalls)
    }

    @Test
    fun `a missing exit record leaves a trace line and counts nothing`() {
        exitVerdict = PreviousExit.Unrecorded("no record of the previous launch")
        start()
        start()
        assertTrue(tracesWith("wake-guard-exit").any { it.contains("no record of the previous launch") })
        assertEquals("0", counterFile().readText(Charsets.UTF_8))
    }

    @Test
    fun `a failing exit lookup leaves a trace line and counts nothing`() {
        exitError = IllegalStateException("lookup failed")
        start()
        start()
        assertTrue(tracesWith("wake-guard-exit").any { it.contains("lookup failed: IllegalStateException") })
        assertEquals("0", counterFile().readText(Charsets.UTF_8))
    }

    @Test
    fun `two plain crashes in a row fire the guard`() {
        exitVerdict = PreviousExit.Recorded(EXIT_CRASH)
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
    }

    @Test
    fun `an unknown exit with the spotter marker set fires with the spotter trigger`() {
        exitVerdict = PreviousExit.Recorded(EXIT_UNKNOWN)
        assertFalse(start())
        spotterMarker().writeText(clockMillis.toString())
        assertTrue(start())
        assertTrue(logged.any { it.second.contains(TRIGGER_SPOTTER) })
    }

    @Test
    fun `two freezer stops in a row do not fire the guard`() {
        exitVerdict = PreviousExit.Recorded(EXIT_FREEZER)
        assertFalse(start())
        assertFalse(start())
        assertFalse(start())
        assertEquals(0, offCalls)
    }
}
