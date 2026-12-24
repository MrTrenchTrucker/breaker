package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for syncAllowed. Inputs are raw flag ints; no Android class is loaded.
 *
 * 2 = ApplicationInfo.FLAG_DEBUGGABLE (debuggable build)
 * 1 = ApplicationInfo.FLAG_SYSTEM (a non-debuggable flag bit)
 * 3 = FLAG_SYSTEM + FLAG_DEBUGGABLE together (mixed bits) */
internal class SyncAllowedTest {

    @Test
    fun `debuggable flag alone is allowed`() {
        assertTrue("syncAllowed(FLAG_DEBUGGABLE) must be true", syncAllowed(2))
    }

    @Test
    fun `no flags is a release build and is allowed since the gate is passed`() {
        assertTrue("syncAllowed(0) must be true", syncAllowed(0))
    }

    @Test
    fun `a non debuggable flag bit alone is allowed since the gate is passed`() {
        // 1 = FLAG_SYSTEM, not FLAG_DEBUGGABLE
        assertTrue("syncAllowed(FLAG_SYSTEM) must be true", syncAllowed(1))
    }

    @Test
    fun `mixed bits with debuggable set is allowed`() {
        // 3 = FLAG_SYSTEM (1) + FLAG_DEBUGGABLE (2)
        assertTrue("syncAllowed(FLAG_SYSTEM or FLAG_DEBUGGABLE) must be true", syncAllowed(3))
    }

    @Test
    fun `a release build stays off while the release gate is not passed`() {
        assertFalse("syncAllowed(0, gate not passed) must be false", syncAllowed(0, releaseGatePassed = false))
        assertFalse("syncAllowed(FLAG_SYSTEM, gate not passed) must be false", syncAllowed(1, releaseGatePassed = false))
    }

    @Test
    fun `a release build may sync only once the release gate is passed`() {
        assertTrue("syncAllowed(0, gate passed) must be true", syncAllowed(0, releaseGatePassed = true))
    }

    @Test
    fun `a debuggable build may sync whatever the release gate says`() {
        assertTrue("syncAllowed(FLAG_DEBUGGABLE, gate not passed) must be true", syncAllowed(2, releaseGatePassed = false))
        assertTrue("syncAllowed(FLAG_DEBUGGABLE, gate passed) must be true", syncAllowed(2, releaseGatePassed = true))
    }

    @Test
    fun `the release switch is on since the project owner signed off the Phase 19 gate`() {
        assertEquals(
            "SYNC_RELEASE_GATE_PASSED must be true: docs/04-build-order.md marks the Phase 19 gate passed",
            true,
            SYNC_RELEASE_GATE_PASSED,
        )
    }
}
