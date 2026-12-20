package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** The crash-loop markers with Voice control on, a launch that survives, and the settings and read failures. */
class WakeGuardTest : WakeGuardFixture() {

    @Test
    fun `a voice read that throws keeps the markers and the count and writes a read failure line`() {
        // The shape of a read through a context whose application context is null.
        File(tmp.root, WAKE_INIT_MARKER).writeText("1")
        File(tmp.root, WAKE_LAUNCH_MARKER).writeText("1")
        val guard = newGuard(voiceOn = { throw NullPointerException("application context is null") })
        assertFalse("a failed read must not fire", guard.checkAtStart())
        assertTrue("a failed read must keep the spotter marker", File(tmp.root, WAKE_INIT_MARKER).exists())
        assertTrue("a failed read must keep the launch marker", File(tmp.root, WAKE_LAUNCH_MARKER).exists())
        assertEquals("a failed read must not turn Voice control off", 0, offCalls)
        assertEquals("a failed read must write one read failure line", 1, logged.size)
        assertTrue("the read failure line has its own file name", logged.single().first.startsWith("wake-guard-read-"))
        assertTrue("the read failure line names the exception", logged.single().second.contains("NullPointerException"))
    }

    @Test
    fun `a launch whose voice read throws writes no launch marker and writes a read failure line`() {
        val timer = FakeDelayedPost()
        val guard = newGuard(timer, voiceOn = { throw IllegalStateException("no context") })
        guard.markLaunch()
        assertFalse("a failed read must not write the launch marker", File(tmp.root, WAKE_LAUNCH_MARKER).exists())
        assertTrue("the failed launch read must be traced", logged.any { it.first.startsWith("wake-guard-read-") })
    }

    @Test
    fun `markSurvivedAfter removes the spotter marker after the survive time`() {
        val timer = FakeDelayedPost()
        val guard = newGuard(timer)
        guard.markPending()
        guard.markSurvivedAfter(WAKE_SURVIVE_MS) { true }
        timer.advance(WAKE_SURVIVE_MS - 1)
        assertTrue("the spotter marker must stay until the survive time", File(tmp.root, WAKE_INIT_MARKER).exists())
        timer.advance(1)
        assertFalse("the spotter marker must go at the survive time", File(tmp.root, WAKE_INIT_MARKER).exists())
    }

    @Test
    fun `markSurvivedAfter leaves the spotter marker when a later start has been made`() {
        val timer = FakeDelayedPost()
        val guard = newGuard(timer)
        guard.markPending()
        guard.markSurvivedAfter(WAKE_SURVIVE_MS) { false }
        timer.advance(WAKE_SURVIVE_MS)
        assertTrue("the later start owns the spotter marker", File(tmp.root, WAKE_INIT_MARKER).exists())
    }

    @Test
    fun `a normal cold start followed by one quick exit does not fire`() {
        assertFalse(start())
        assertFalse(start())
        assertEquals(0, offCalls)
        assertNull(WakeNotice.pending(tmp.root))
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `a quick exit then a fifteen second survival then a quick exit does not fire`() {
        assertFalse(start())
        assertFalse(start())
        launchTimer.advance(LAUNCH_SURVIVE_SECONDS * 1_000L)
        assertFalse(start())
        assertFalse(start())
        assertEquals(0, offCalls)
        assertNull(WakeNotice.pending(tmp.root))
    }

    @Test
    fun `the launch marker is on disk from the start of the launch and cleared after the survive time`() {
        assertFalse(start())
        assertTrue(launchMarker().exists())
        launchTimer.advance(LAUNCH_SURVIVE_SECONDS * 1_000L - 1)
        assertTrue(launchMarker().exists())
        launchTimer.advance(1)
        assertFalse(launchMarker().exists())
    }

    @Test
    fun `one early death with the spotter marker set fires with the spotter trigger`() {
        assertFalse(start())
        newGuard().markPending()
        assertTrue(start())
        assertEquals(1, offCalls)
        assertEquals(WAKE_GUARD_NOTICE, WakeNotice.pending(tmp.root))
        assertEquals("voice control turned off after a native stop; trigger: spotter marker\n", logged[0].second)
    }

    @Test
    fun `a spotter marker after a launch that survived does not fire and is consumed`() {
        assertFalse(start())
        newGuard().markPending()
        launchTimer.advance(LAUNCH_SURVIVE_SECONDS * 1_000L)
        assertFalse(start())
        assertEquals(0, offCalls)
        assertFalse(spotterMarker().exists())
    }

    @Test
    fun `after the guard fired nothing counts until voice control is turned on and the early deaths come again`() {
        exitReason = EXIT_CRASH_NATIVE
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        assertFalse(start())
        assertFalse(start())
        assertFalse(start())
        assertEquals(1, offCalls)
        voice = true
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        assertEquals(2, offCalls)
    }

    @Test
    fun `a failed settings write keeps the early deaths so the next start fires`() {
        exitReason = EXIT_CRASH_NATIVE
        assertFalse(start())
        assertFalse(start())
        offError = IOException("settings write refused")
        assertFalse(start())
        assertEquals(1, offCalls)
        assertNull(WakeNotice.pending(tmp.root))
        assertTrue(logged.isEmpty())
        offError = null
        assertTrue(start())
        assertEquals(WAKE_GUARD_NOTICE, WakeNotice.pending(tmp.root))
    }

    @Test
    fun `markPending writes the clock time into the spotter marker file`() {
        newGuard().markPending()
        assertEquals(clockMillis.toString(), spotterMarker().readText().trim())
    }

    @Test
    fun `markSurvived removes the spotter marker and a second call does nothing`() {
        val guard = newGuard()
        guard.markPending()
        guard.markSurvived()
        guard.markSurvived()
        assertFalse(spotterMarker().exists())
    }

    @Test
    fun `the survive times the threshold and the file names are the named constants`() {
        assertEquals(8_000L, WAKE_SURVIVE_MS)
        assertEquals(15L, LAUNCH_SURVIVE_SECONDS)
        assertEquals(2, EARLY_DEATHS_TO_FIRE)
        assertEquals("wake-init.pending", WAKE_INIT_MARKER)
        assertEquals("wake-launch.pending", WAKE_LAUNCH_MARKER)
        assertEquals("wake-early-deaths.txt", WAKE_EARLY_DEATHS_FILE)
        assertEquals("wake-early-deaths.txt.tmp", WAKE_EARLY_DEATHS_TEMP)
        assertEquals("wake-notice-pending.txt", WAKE_NOTICE_PENDING)
    }
}
