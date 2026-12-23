package dev.breaker.dictation.auth.client

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * A sign-in stores the keys of an account and then its session, with no request between the two. The logout of the
 * earlier session comes after both and after the guard is told, so a process that ends while an earlier server is slow
 * to answer never leaves the keys of one account beside the session of another. The process end is an [Error] out
 * of the logout request, which nothing in the service catches. Each case runs for a login, a registration and a
 * completed reset.
 */
class SessionBeforeEarlierLogoutTest {
    private class ProcessEnds : Error("the process ends here")

    private class LoggingGuard(private val log: MutableList<String>) : AccountChangeGuard {
        private var entered = false
        override val beforeStoreEntered: Boolean get() = entered
        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            entered = true
            log += "guard.beforeStore"
        }
        override fun commit() {
            entered = false
            log += "guard.commit"
        }
        override fun abandon() {
            entered = false
            log += "guard.abandon"
        }
    }

    /** One way to sign in: the answers it needs up to the login-shaped reply, and the call. */
    private class SignIn(
        val name: String,
        val answers: (KeyRig) -> Unit,
        val call: (ServerAuthService) -> Unit,
    )

    private val signIns: List<SignIn> = listOf(
        SignIn("login", { it.rig.answerSaltOk() }, { it.login("ada", testPassword()) }),
        SignIn("register", { it.http.answer(201) }, { it.register("ada", testPassword()) }),
        SignIn("reset", { }, { it.completeReset("ada", "reset-ada-123".toCharArray(), testPassword()) }),
    )

    /** A rig that holds the earlier session and waits for a sign-in of [signIn] at another server. */
    private fun rigFor(signIn: SignIn): KeyRig {
        val kr = KeyRig()
        kr.sessions.stored = ADA_RECORD
        // The account number is the same on both servers: the guard cannot tell the two accounts apart.
        kr.rig.base = OTHER_BASE
        signIn.answers(kr)
        kr.http.answer(200, keyedLoginBody("tok-new", GOOD_KEY_VERSION))
        return kr
    }

    private fun serviceOf(kr: KeyRig): ServerAuthService =
        ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = KeyLoggingSessionVault(kr.sessions, kr.log),
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            guard = LoggingGuard(kr.log),
        )

    /** The keys and the session on the phone are both those of the new sign-in. */
    private fun assertBothAreNew(case: String, kr: KeyRig) {
        assertEquals("$case: the new keys are stored", GOOD_KEY_VERSION, kr.credentials.readKeys()?.keyVersion)
        val stored = SessionRecord.decode(kr.sessions.stored!!)!!
        assertEquals("$case: the session beside them is the new one", "tok-new", stored.session.token)
        assertEquals("$case: with its own server", OTHER_BASE, stored.server)
    }

    @Test
    fun `the earlier logout goes out after the keys the session and the guard`() {
        for (signIn in signIns) {
            val kr = rigFor(signIn)
            kr.http.answer(200)
            signIn.call(serviceOf(kr))
            assertEquals(
                signIn.name + ": the order from the keys on",
                listOf("keys.saveKeys", "session.save", "guard.commit", "http POST $LOGOUT_URL"),
                kr.log.dropWhile { it != "keys.saveKeys" },
            )
            assertEquals(signIn.name, listOf<String?>("Bearer tok-out"), kr.logoutBearers())
        }
    }

    @Test
    fun `a process that ends in the earlier logout leaves the keys and the session of one account`() {
        for (signIn in signIns) {
            val kr = rigFor(signIn)
            kr.onSend = { request -> if (request.url == LOGOUT_URL) throw ProcessEnds() }
            assertThrows(signIn.name, ProcessEnds::class.java) { signIn.call(serviceOf(kr)) }
            assertBothAreNew(signIn.name, kr)
            assertEquals(signIn.name + ": the guard is told", 1, kr.log.count { it == "guard.commit" })
        }
    }

    @Test
    fun `an earlier logout that fails changes nothing`() {
        val failures = listOf<(KeyRig) -> Unit>(
            { it.http.failWith(IOException("fake connection refused")) },
            { it.http.failWith(IllegalStateException("fake port failure")) },
            { it.http.answer(500) },
        )
        for (signIn in signIns) {
            for (fail in failures) {
                val kr = rigFor(signIn)
                fail(kr)
                signIn.call(serviceOf(kr))
                assertBothAreNew(signIn.name, kr)
                assertEquals(signIn.name, listOf<String?>("Bearer tok-out"), kr.logoutBearers())
                assertFalse(signIn.name + ": the guard keeps the sign-in", kr.log.contains("guard.abandon"))
                assertFalse(signIn.name + ": the keys stay", kr.log.contains("keys.wipeAll"))
            }
        }
    }

    @Test
    fun `a sign-in whose session cannot be stored clears both stores and then revokes both sessions`() {
        for (signIn in signIns) {
            val kr = rigFor(signIn)
            val refusal = FakeVaultRefusal()
            kr.sessions.saveFailure = refusal
            kr.http.answer(200)
            kr.http.answer(200)
            assertNotNull(signIn.name + ": an earlier session is stored", kr.sessions.stored)
            kr.onSend = { request ->
                if (request.url.endsWith("/v1/auth/logout")) {
                    assertNull(signIn.name + ": no session while a logout runs", kr.sessions.stored)
                    assertNull(signIn.name + ": no keys while a logout runs", kr.credentials.readKeys())
                }
            }
            val thrown = assertThrows(FakeVaultRefusal::class.java) { signIn.call(serviceOf(kr)) }
            assertSame(signIn.name, refusal, thrown)
            val logouts = kr.http.requests.takeLast(2).map { it.url to headerValue(it, "Authorization") }
            assertEquals(
                signIn.name + ": the earlier session first, each at its own server",
                listOf<Pair<String, String?>>(
                    LOGOUT_URL to "Bearer tok-out",
                    "$OTHER_BASE/v1/auth/logout" to "Bearer tok-new",
                ),
                logouts,
            )
            assertEquals(signIn.name + ": the guard ends the sign-in", "guard.abandon", kr.log.last())
        }
    }

    private companion object {
        const val OTHER_BASE = "https://other.example"
    }
}
