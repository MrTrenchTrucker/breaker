package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * The count and the markers on disk: a partial marker is not live, a corrupt count reads as one and is traced, a
 * count is written through a temp file and renamed, and a failed write is traced and keeps the launch marker.
 */
class WakeGuardCounterTest : WakeGuardFixture() {

    @Test
    fun `a half written spotter marker is not a live marker`() {
        counterFile().writeText("1")
        spotterMarker().writeText("17660")
        assertFalse("a partial spotter marker must not fire", newGuard().checkAtStart())
        assertEquals(0, offCalls)
        assertFalse("a partial spotter marker must be removed", spotterMarker().exists())
        assertEquals("the partial marker must leave one trace line", 1, tracesWith("wake-guard-marker-").size)
    }

    @Test
    fun `a corrupt counter counts as one and leaves a trace`() {
        counterFile().writeText("x1")
        assertFalse(newGuard().checkAtStart())
        assertEquals("a corrupt counter must read as one", "1", counterFile().readText().trim())
        val traces = tracesWith("wake-guard-count-")
        assertEquals(1, traces.size)
        assertTrue("the trace names the unreadable count", traces.single().contains("could not be read"))
    }

    @Test
    fun `an interrupted counter write keeps the last good value`() {
        counterFile().writeText("0")
        File(tmp.root, WAKE_LAUNCH_MARKER).writeText(clockMillis.toString())
        exitReason = EXIT_SIGNALED
        renameError = IOException("interrupted before the rename")
        assertFalse(newGuard().checkAtStart())
        assertEquals("the last good count must survive an interrupted write", "0", counterFile().readText().trim())
        assertEquals("the launch marker must survive a failed count write", clockMillis.toString(), launchMarker().readText().trim())
    }

    @Test
    fun `a counter write failure leaves a trace and keeps the launch marker`() {
        counterFile().writeText("0")
        File(tmp.root, WAKE_LAUNCH_MARKER).writeText(clockMillis.toString())
        exitReason = EXIT_SIGNALED
        renameError = IOException("no space left")
        newGuard().checkAtStart()
        val traces = tracesWith("wake-guard-count-")
        assertEquals(1, traces.size)
        assertTrue("the trace names the failed count write", traces.single().contains("could not be written"))
        assertTrue("the next start must see the launch marker", launchMarker().exists())
    }

    @Test
    fun `the counter is written to a temp file and renamed over the counter`() {
        assertFalse(start())
        assertEquals(listOf(WAKE_EARLY_DEATHS_TEMP to WAKE_EARLY_DEATHS_FILE), renamed)
    }
}
