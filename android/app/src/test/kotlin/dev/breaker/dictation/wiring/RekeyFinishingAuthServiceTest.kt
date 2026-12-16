package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.AuthService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RekeyFinishingAuthServiceTest {

    private val session = AuthSession(
        userId = "user-one",
        username = "alice",
        token = "token-one",
        role = UserRole.USER,
        scopes = setOf(TokenScope.TRANSCRIBE),
        accountId = 1L,
    )

    /** Records each call in order; answers the session, or refuses when none is given. */
    private class RecordingAuth(
        private val answer: AuthSession?,
        private val events: MutableList<String>,
    ) : AuthService {
        override fun register(username: String, password: CharArray): AuthSession {
            events += "register"
            return answer ?: throw IllegalStateException("refused")
        }

        override fun login(username: String, password: CharArray): AuthSession {
            events += "login"
            return answer ?: throw IllegalStateException("refused")
        }

        override fun logout() {
            events += "logout"
        }

        override fun currentSession(): AuthSession? = answer
    }

    @Test
    fun `a good login runs the finish once, after the inner login has returned`() {
        val events = mutableListOf<String>()
        val wrapped = RekeyFinishingAuthService(RecordingAuth(session, events)) { events += "finish" }

        val result = wrapped.login("alice", "pw".toCharArray())

        assertSame(session, result)
        assertEquals(listOf("login", "finish"), events)
    }

    @Test
    fun `a failed login does not run the finish`() {
        val events = mutableListOf<String>()
        val wrapped = RekeyFinishingAuthService(RecordingAuth(null, events)) { events += "finish" }

        assertThrows(IllegalStateException::class.java) { wrapped.login("alice", "pw".toCharArray()) }

        assertEquals(listOf("login"), events)
    }

    @Test
    fun `register does not run the finish, with or without an install code`() {
        val events = mutableListOf<String>()
        val wrapped = RekeyFinishingAuthService(RecordingAuth(session, events)) { events += "finish" }

        wrapped.register("alice", "pw".toCharArray())
        assertEquals(listOf("register"), events)

        events.clear()
        wrapped.register("alice", "pw".toCharArray(), null)
        assertEquals(listOf("register"), events)
    }

    @Test
    fun `logout and the stored session are the inner service's`() {
        val events = mutableListOf<String>()
        val wrapped = RekeyFinishingAuthService(RecordingAuth(session, events)) { events += "finish" }

        assertSame(session, wrapped.currentSession())
        wrapped.logout()

        assertEquals(listOf("logout"), events)
    }
}
