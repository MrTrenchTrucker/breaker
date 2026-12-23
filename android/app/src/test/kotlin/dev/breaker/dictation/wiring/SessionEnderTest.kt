package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a refused session does to the live flag, with the steps of the sync side, the sign-in and the main thread
 * put in order by hand: the main post keeps its blocks until the test runs them, so no second thread is needed.
 */
class SessionEnderTest {

    private fun session(token: String, base: String = "https://server.test"): AddressedSession =
        AddressedSession(base, AuthSession("u1", "user", token, UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L))

    /** A main post that keeps each block until [runAll]. */
    private class QueuedMain : MainPost {
        val blocks = mutableListOf<() -> Unit>()

        override fun post(block: () -> Unit) {
            blocks += block
        }

        fun runAll() {
            val waiting = blocks.toList()
            blocks.clear()
            waiting.forEach { it() }
        }
    }

    private val first = session("tok-first")
    private val second = session("tok-second")
    private var stored: AddressedSession? = first
    private val state = SessionLiveState(true)
    private val main = QueuedMain()
    private var redraws = 0

    private fun ender(current: () -> AddressedSession? = { stored }): SessionEnder =
        SessionEnder(current, { state }, main) { redraws += 1 }

    /** What a sign-in does, in its order: the session is stored, then the main thread sets the flag live. */
    private fun signIn(next: AddressedSession) {
        stored = next
        state.setLive(true)
    }

    @Test
    fun `every sign-in counts one turn, also when the flag does not change`() {
        val counted = SessionLiveState(false)
        assertEquals(0, counted.liveTurn())
        counted.setLive(true)
        counted.setLive(true)
        assertEquals(2, counted.liveTurn())
        counted.setLive(false)
        assertEquals("app: a sign-out must not count as a sign-in", 2, counted.liveTurn())
        assertFalse(counted.liveNow())
    }

    @Test
    fun `a refused stored session ends the live flag on the main thread and draws Home once`() {
        ender().refused(session("tok-first"))
        assertTrue("app: the flag must not change off the main thread", state.liveNow())
        main.runAll()
        assertFalse("app: a refused session must end the live flag", state.liveNow())
        assertEquals(1, redraws)
    }

    @Test
    fun `the redraw comes after the flag`() {
        val seen = mutableListOf<Boolean>()
        SessionEnder({ stored }, { state }, main) { seen += state.liveNow() }.refused(first)
        main.runAll()
        assertEquals(listOf(false), seen)
    }

    @Test
    fun `a sign-in that ended before the refusal is read wins`() {
        signIn(second)
        ender().refused(first)
        assertTrue("app: a refusal of another session must post nothing", main.blocks.isEmpty())
        assertTrue(state.liveNow())
    }

    @Test
    fun `a sign-in that ends right after the stored session is read wins`() {
        val current = {
            val read = stored
            signIn(second)
            read
        }
        ender(current).refused(first)
        main.runAll()
        assertTrue("app: the turn must be read before the stored session", state.liveNow())
        assertEquals(0, redraws)
    }

    @Test
    fun `a sign-in that ends between the refusal and the main thread wins`() {
        ender().refused(first)
        signIn(second)
        main.runAll()
        assertTrue("app: a late refusal must not end a new sign-in", state.liveNow())
        assertEquals(0, redraws)
    }

    @Test
    fun `a sign-in that ends after the refusal is shown is live`() {
        ender().refused(first)
        main.runAll()
        assertFalse(state.liveNow())
        signIn(second)
        assertTrue(state.liveNow())
    }

    @Test
    fun `the same token at another address is another session`() {
        ender().refused(session("tok-first", base = "https://other.test"))
        assertTrue(main.blocks.isEmpty())
    }

    @Test
    fun `no stored session posts nothing`() {
        stored = null
        ender().refused(first)
        assertTrue(main.blocks.isEmpty())
    }

    @Test
    fun `a repeated refusal of one session draws Home once`() {
        val subject = ender()
        subject.refused(first)
        subject.refused(first)
        main.runAll()
        assertFalse(state.liveNow())
        assertEquals(1, redraws)
    }

    @Test
    fun `a throw while reading, posting or drawing never leaves the ender`() {
        ender { throw IllegalStateException("no read") }.refused(first)
        assertTrue(state.liveNow())

        val refusing = object : MainPost {
            override fun post(block: () -> Unit): Unit = throw IllegalStateException("no post")
        }
        SessionEnder({ stored }, { state }, refusing) { redraws += 1 }.refused(first)
        assertTrue(state.liveNow())

        SessionEnder({ stored }, { state }, main) { throw IllegalStateException("no drawing") }.refused(first)
        main.runAll()
        assertFalse("app: the flag must be ended even when the drawing fails", state.liveNow())
    }
}
