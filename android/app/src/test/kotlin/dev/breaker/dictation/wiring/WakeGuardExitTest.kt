package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.breaker.dictation.host.RefusalHold

/**
 * The early-death rule read from the previous process's exit reason: a crash or a signal kill counts, a user close,
 * a system stop or a permission change does not. The notice waits on disk until the launcher has shown it once.
 */
class WakeGuardExitTest : WakeGuardFixture() {

    @Test
    fun `two crashes in a row fire the guard and the log line names the trigger`() {
        exitReason = EXIT_CRASH_NATIVE
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        assertEquals(1, offCalls)
        assertFalse(voice)
        assertEquals(WAKE_GUARD_NOTICE, WakeNotice.pending(tmp.root))
        assertEquals(1, logged.size)
        assertTrue(logged[0].first.startsWith("wake-guard-"))
        assertTrue(logged[0].first.endsWith(".txt"))
        assertEquals("voice control turned off after a native stop; trigger: two early deaths\n", logged[0].second)
    }

    @Test
    fun `two quick closes by the user do not turn voice off`() {
        exitReason = EXIT_USER_REQUESTED
        assertFalse(start())
        assertFalse(start())
        assertFalse(start())
        assertEquals("a user close must never turn Voice control off", 0, offCalls)
        assertTrue(voice)
        assertNull(WakeNotice.pending(tmp.root))
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `exits that are not crashes never count as early deaths`() {
        val notCrashes = listOf(
            EXIT_USER_STOPPED,
            EXIT_EXIT_SELF,
            EXIT_PERMISSION_CHANGE,
            EXIT_DEPENDENCY_DIED,
            EXIT_LOW_MEMORY,
        )
        for (reason in notCrashes) {
            exitReason = reason
            assertFalse(start())
            assertFalse(start())
            assertFalse(start())
        }
        assertEquals(0, offCalls)
        assertTrue(voice)
    }

    @Test
    fun `a signal kill counts as an early death`() {
        exitReason = EXIT_SIGNALED
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        assertEquals(1, offCalls)
    }

    @Test
    fun `the notice survives a kill before it is shown`() {
        exitReason = EXIT_CRASH_NATIVE
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        // A restart keeps no memory: the next start must find the notice on disk.
        assertFalse(start())
        assertEquals("the notice must wait on disk until it is shown", WAKE_GUARD_NOTICE, WakeNotice.pending(tmp.root))
        assertEquals(1, offCalls)
    }

    @Test
    fun `the notice is shown once and not again`() {
        exitReason = EXIT_CRASH_NATIVE
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        assertEquals(WAKE_GUARD_NOTICE, WakeNotice.pending(tmp.root))
        WakeNotice.shown(WAKE_GUARD_NOTICE, tmp.root)
        assertNull("a shown notice must be deleted", WakeNotice.pending(tmp.root))
        assertFalse(start())
        assertNull("a shown notice must not come back on a later start", WakeNotice.pending(tmp.root))
    }

    @Test
    fun `the launcher takes the held notice once and the take deletes the notice file`() {
        exitReason = EXIT_CRASH_NATIVE
        assertFalse(start())
        assertFalse(start())
        assertTrue(start())
        val hold = RefusalHold()
        WakeNotice.restore(tmp.root, hold)
        assertEquals("the restored notice must be the held sentence", WAKE_GUARD_NOTICE, hold.take())
        assertNull("the take must delete the notice file", WakeNotice.pending(tmp.root))
        assertNull("a second take must find nothing", hold.take())
    }
}
