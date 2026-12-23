package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.SignInAttempt
import dev.breaker.dictation.core.model.SignInPrivateKey
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.HandoffReceipt
import dev.breaker.dictation.core.port.HandoffReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** When the after-sign-in step runs: once behind every sign-in that succeeds, never behind a failed one. */
class AfterSignInTest {

    private val session = AuthSession("u1", "user", "tok-1", UserRole.USER, setOf(TokenScope.TRANSCRIBE), 1L)
    private val events = mutableListOf<String>()

    private inner class Auth(private val answer: AuthSession?) : AuthService {
        private fun answered(name: String): AuthSession {
            events += name
            return answer ?: throw IllegalStateException("refused")
        }

        override fun register(username: String, password: CharArray): AuthSession = answered("register")
        override fun register(username: String, password: CharArray, installCode: String?): AuthSession = answered("register with code")
        override fun login(username: String, password: CharArray): AuthSession = answered("login")
        override fun logout() {
            events += "logout"
        }

        override fun currentSession(): AuthSession? = answer
    }

    private fun wrapped(answer: AuthSession?): AuthService =
        SignedInAuthService(RekeyFinishingAuthService(Auth(answer)) { events += "finish" }) { events += "after" }

    private fun rekey(): RekeyWiring =
        RekeyWiring({ error("the crypto service is not used by these tests") }) { error("the auth service is not used by these tests") }

    private fun attempt(): SignInAttempt = SignInAttempt(
        "A".repeat(43).toByteArray(Charsets.US_ASCII),
        SignInPrivateKey(ByteArray(32) { 3 }),
        ByteArray(32) { 1 },
        "D".repeat(43),
    )

    @Test
    fun `a good login runs the step once, after the rekey finish`() {
        assertSame(session, wrapped(session).login("ada", "pw".toCharArray()))
        assertEquals(listOf("login", "finish", "after"), events)
    }

    @Test
    fun `a register runs the step once, with and without an install code`() {
        assertSame(session, wrapped(session).register("ada", "pw".toCharArray()))
        assertSame(session, wrapped(session).register("ada", "pw".toCharArray(), "code"))
        assertEquals(listOf("register", "after", "register with code", "after"), events)
    }

    @Test
    fun `a failed login or register runs no step`() {
        val refused = wrapped(null)
        assertThrows(IllegalStateException::class.java) { refused.login("ada", "pw".toCharArray()) }
        assertThrows(IllegalStateException::class.java) { refused.register("ada", "pw".toCharArray()) }
        assertThrows(IllegalStateException::class.java) { refused.register("ada", "pw".toCharArray(), null) }
        assertEquals(listOf("login", "register", "register with code"), events)
    }

    @Test
    fun `a logout runs no step`() {
        wrapped(session).logout()
        assertEquals(listOf("logout"), events)
    }

    @Test
    fun `the step is read at call time and a throw in it is swallowed`() {
        val subject = rekey()
        subject.signedIn()
        subject.afterSignIn = { events += "after" }
        subject.signedIn()
        subject.afterSignIn = { throw IllegalStateException("no drain") }
        subject.signedIn()
        assertEquals(listOf("after"), events)
    }

    @Test
    fun `a website return that is not finished runs no step`() {
        val subject = rekey()
        subject.afterSignIn = { events += "after" }
        val waiting = subject.handoff(HandoffReceiver { _, _ -> HandoffReceipt.NOT_FINISHED })
        assertEquals(HandoffReceipt.NOT_FINISHED, waiting.onHandoff("code", attempt()))
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `a reset runs the step once after the reset and a failed one runs none`() {
        val good = finishingReset(ResetCompleter { _, _, _ -> events += "reset" }) { events += "after" }
        good.complete("ada", "code".toCharArray(), "pw".toCharArray())
        assertEquals(listOf("reset", "after"), events)

        val bad = finishingReset(ResetCompleter { _, _, _ -> throw IllegalStateException("refused") }) { events += "after" }
        assertThrows(IllegalStateException::class.java) { bad.complete("ada", "code".toCharArray(), "pw".toCharArray()) }
        assertEquals(listOf("reset", "after"), events)
    }
}
