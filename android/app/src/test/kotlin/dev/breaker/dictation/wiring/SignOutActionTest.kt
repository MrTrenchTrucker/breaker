package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.port.AuthService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An auth service that notes its logout in [events]; [duringLogout] runs while the logout call is under way. */
private class SignOutActionAuth(
    private val events: MutableList<String>,
    private val duringLogout: () -> Unit,
) : AuthService {
    override fun register(username: String, password: CharArray): AuthSession =
        throw UnsupportedOperationException("register is not used by the sign-out action tests")

    override fun login(username: String, password: CharArray): AuthSession =
        throw UnsupportedOperationException("login is not used by the sign-out action tests")

    override fun logout() {
        events.add("logout")
        duringLogout()
    }

    override fun currentSession(): AuthSession? = null
}

/**
 * The function the launcher calls, [signOutAction], with the background and the main post in the test's hand: each
 * step must reach its own slot of the handler, so a clear that lands in the redraw slot turns this red.
 */
class SignOutActionTest {
    private val events: MutableList<String> = ArrayList()
    private val state = SessionLiveState(true)
    private val background = ManualBackground()
    private val main = ManualMain()

    private fun action(duringLogout: () -> Unit = { }, beforeLogout: () -> Unit): () -> Unit = signOutAction(
        authService = SignOutActionAuth(events, duringLogout),
        sessionLive = state,
        clearAll = { events.add("clear") },
        refresh = { events.add("redraw live=" + state.liveNow()) },
        pushForSignout = { events.add("push") },
        beforeLogout = beforeLogout,
        background = background,
        main = main,
    )

    @Test
    fun `the real action clears on the background and redraws on the main thread after the session ends`() {
        action { events.add("owner") }()
        assertEquals("app: sign out: a step ran on the calling thread", emptyList<String>(), events)
        background.runAll()
        assertEquals("app: sign out: the background steps", listOf("push", "owner", "logout", "clear"), events)
        assertTrue("app: sign out: the live flag changed off the main thread", state.liveNow())
        main.drain()
        assertEquals("app: sign out: the main step", listOf("push", "owner", "logout", "clear", "redraw live=false"), events)
    }

    @Test
    fun `a sign-in that ends while the logout call runs stays live and Home is drawn`() {
        action(duringLogout = { state.setLive(true) }) { }()
        background.runAll()
        main.drain()
        assertTrue("app: sign out: the sign-out ended the session of a newer sign-in", state.liveNow())
        assertEquals("app: sign out: the steps", listOf("push", "logout", "clear", "redraw live=true"), events)
    }

    @Test
    fun `a sign-in from before the logout call ends with the sign-out`() {
        state.setLive(true)
        action { state.setLive(true) }()
        background.runAll()
        main.drain()
        assertFalse("app: sign out: the session stays live", state.liveNow())
    }

    @Test
    fun `an owner step that throws stops neither the logout nor the clear nor the redraw`() {
        action { throw IllegalStateException("the owner cannot be written") }()
        background.runAll()
        main.drain()
        assertEquals("app: sign out: the steps after a failed owner step", listOf("push", "logout", "clear", "redraw live=false"), events)
        assertFalse("app: sign out: the session stays live", state.liveNow())
    }
}
