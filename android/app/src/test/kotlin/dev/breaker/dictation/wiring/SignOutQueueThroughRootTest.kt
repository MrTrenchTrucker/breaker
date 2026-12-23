package dev.breaker.dictation.wiring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What happens to the queue between a session and the next sign-in, through the real root, the real guard and the
 * real sign-out action. A session the server refuses stays in the vault, so its next sign-in runs without a sign-out.
 */
class SignOutQueueThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { SignOutQueueRig(tmp.root) }
    private val full: List<String> = listOf("take-a", "delete-b")

    @Test
    fun `a sign-out keeps the queue and the same person finds it again`() {
        rig.seedSession(7L)
        rig.signOut()
        assertNull("app: the sign-out left a session", rig.root.authService.currentSession())
        assertEquals("app: the queue after the sign-out", full, rig.queue)
        assertEquals("app: the owner after the sign-out", OwnerState.Known(7L), rig.ownerFile.read())
        assertTrue("app: the return is not handled", rig.signInAsSeven())
        assertEquals("app: the queue after the same person signs in", full, rig.queue)
        assertTrue("app: the drain gets no session", rig.gateIsOpen())
    }

    @Test
    fun `a sign-out keeps the queue and another person clears it before a drain gets a session`() {
        rig.seedSession(1L)
        rig.signOut()
        assertEquals("app: the queue after the sign-out", full, rig.queue)
        assertTrue("app: the return is not handled", rig.signInAsSeven())
        assertTrue("app: another person takes over the queue", rig.queue.isEmpty())
        assertEquals("app: the gate during the clear", false, rig.gateOpenAtClear)
        assertEquals("app: the owner after the sign-in", OwnerState.Known(7L), rig.ownerFile.read())
    }

    @Test
    fun `a sign-out of a record without an account id clears the queue`() {
        rig.seedSession(null)
        rig.signOut()
        assertTrue("app: a queue that names nobody is kept", rig.queue.isEmpty())
        assertEquals("app: an owner is guessed", OwnerState.None, rig.ownerFile.read())
        assertFalse("app: the sign-out marker stays set", rig.markers.signOutClearMarkerIsSet())
    }

    @Test
    fun `a refused session that signs in as the same person keeps the queue`() {
        rig.seedSession(7L)
        rig.ownerFile.write(7L)
        assertTrue("app: the return is not handled", rig.signInAsSeven())
        assertEquals("app: the queue after the same person signs in", full, rig.queue)
        assertNull("app: the guard ran a clear", rig.gateOpenAtClear)
    }

    @Test
    fun `a refused session that signs in as another person clears the queue before a drain gets a session`() {
        rig.seedSession(1L)
        rig.ownerFile.write(1L)
        assertTrue("app: the return is not handled", rig.signInAsSeven())
        assertTrue("app: another person takes over the queue", rig.queue.isEmpty())
        assertEquals("app: the gate during the clear", false, rig.gateOpenAtClear)
        assertTrue("app: the drain gets no session after the sign-in", rig.gateIsOpen())
    }
}
