package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val COPIES_CHANGE_URL = "https://box.example/v1/auth/change-password"
private const val COPIES_SENTENCE =
    "Some agent results could not be saved first, so your password was not changed. Try again later."
private const val CONVERSION = "conversion"

/** The step that saves waiting agent results: when it runs, what stops a change, what is counted. */
class ChangePasswordWaitingCopiesTest {
    /** A signed-in rig with keys at version 1, and a service whose key ports carry the step. */
    private class Wiring(vault: ((KeyRig) -> CredentialVault)? = null) {
        val rig = KeyRig()
        var answer: () -> Int? = { 0 }
        var calls = 0
        val service: ServerAuthService

        init {
            rig.queueBootstrap()
            rig.login()
            val step = WaitingCopies {
                calls += 1
                rig.log += CONVERSION
                answer()
            }
            service = ServerAuthService(
                baseUrl = { rig.rig.base },
                http = rig.http,
                keyDerivation = rig.derive,
                vault = KeyLoggingSessionVault(rig.sessions, rig.log),
                keyPorts = AccountKeyPorts(
                    rig.accountKeys,
                    rig.crypto,
                    vault?.invoke(rig) ?: rig.credentials,
                    waitingCopies = step,
                ),
                saltSource = { rig.rig.salt },
            )
        }

        fun queueSalt() {
            rig.http.answer(200, saltReplyBody())
        }

        fun queueChange(version: Int) {
            queueSalt()
            rig.http.answer(200, keysReplyBody(version))
        }

        fun change(acceptedLosses: Int = 0): Int? = service.changePassword(
            "old-phrase-of-ada".toCharArray(), "new-phrase-of-ada".toCharArray(), acceptedLosses,
        )
    }

    /** Runs a change that the step must stop, and checks that nothing changed. */
    private fun assertStopped(w: Wiring) {
        val requestsBefore = w.rig.http.requests.size
        val recordBefore = w.rig.sessions.load()
        val sessionSavesBefore = w.rig.log.count { it == "session.save" }
        val keySavesBefore = w.rig.credentials.calls.size
        w.queueSalt()
        val failure = assertThrows(WaitingCopiesFailure::class.java) { w.change() }
        assertEquals(COPIES_SENTENCE, failure.message)
        assertNull("the failure carries no cause", failure.cause)
        assertEquals("only the salt request left", listOf(SALT_URL), w.rig.urls().drop(requestsBefore))
        assertEquals(recordBefore, w.rig.sessions.load())
        assertEquals(sessionSavesBefore, w.rig.log.count { it == "session.save" })
        assertEquals(keySavesBefore, w.rig.credentials.calls.size)
        assertKeysStored(w.rig, 1)
        assertEquals(0, w.service.lastLostResults)
    }

    @Test
    fun `the step runs after the salt request and before the change request`() {
        val w = Wiring()
        val before = w.rig.log.size
        w.queueChange(2)
        w.change()
        assertEquals(
            listOf("http POST $SALT_URL", CONVERSION, "http POST $COPIES_CHANGE_URL"),
            w.rig.log.drop(before).filter { it == CONVERSION || it.startsWith("http ") },
        )
        assertEquals(1, w.calls)
    }

    @Test
    fun `a null answer stops the change and keeps the keys and the session`() {
        val w = Wiring()
        w.answer = { null }
        assertStopped(w)
        assertEquals(1, w.calls)
    }

    @Test
    fun `a throwing step stops the change in the same way`() {
        for (thrown in listOf(IllegalStateException("broken"), IOException("down"))) {
            val w = Wiring()
            w.answer = { throw thrown }
            assertStopped(w)
            assertEquals(1, w.calls)
        }
    }

    @Test
    fun `nothing lost lets the change through and reports none`() {
        val w = Wiring()
        w.queueChange(2)
        assertEquals(2, w.change())
        assertKeysStored(w.rig, 2)
        assertEquals(0, w.service.lastLostResults)
    }

    @Test
    fun `lost results let the change through and are reported`() {
        val w = Wiring()
        w.answer = { 2 }
        w.queueChange(2)
        assertEquals(2, w.change(2))
        assertKeysStored(w.rig, 2)
        assertEquals(2, w.service.lastLostResults)
    }

    @Test
    fun `a refused change reports nothing lost and a later change reports its own`() {
        val w = Wiring()
        w.answer = { 2 }
        w.queueChange(2)
        w.change(2)
        assertEquals(2, w.service.lastLostResults)

        w.queueSalt()
        w.rig.http.answer(409, "")
        val refused = assertThrows(AuthFailure::class.java) { w.change(2) }
        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, refused.reason)
        assertEquals(0, w.service.lastLostResults)

        w.queueChange(3)
        w.change(2)
        assertEquals(2, w.service.lastLostResults)

        w.answer = { 0 }
        w.queueChange(4)
        w.change()
        assertEquals(0, w.service.lastLostResults)
    }

    @Test
    fun `keys that cannot be stored report nothing lost`() {
        val w = Wiring()
        w.answer = { 2 }
        w.rig.credentials.saveFailure = RuntimeException("disk full")
        w.queueChange(2)
        val failure = assertThrows(AuthFailure::class.java) { w.change(2) }
        assertEquals(AuthFailureReason.KEY_STORE_FAILED, failure.reason)
        assertEquals(0, w.service.lastLostResults)
    }

    /** Runs a change that the count must stop, and checks that nothing is sent or stored. */
    private fun assertAsked(w: Wiring, acceptedLosses: Int, count: Int) {
        val requestsBefore = w.rig.http.requests.size
        val recordBefore = w.rig.sessions.load()
        val keySavesBefore = w.rig.credentials.calls.size
        w.answer = { count }
        w.queueSalt()
        val failure = assertThrows(LostResultsNotAccepted::class.java) { w.change(acceptedLosses) }
        assertEquals(count, failure.count)
        assertNull("the failure carries no cause", failure.cause)
        assertEquals("only the salt request left", listOf(SALT_URL), w.rig.urls().drop(requestsBefore))
        assertEquals(recordBefore, w.rig.sessions.load())
        assertEquals(keySavesBefore, w.rig.credentials.calls.size)
        assertKeysStored(w.rig, 1)
        assertEquals(0, w.service.lastLostResults)
    }

    @Test
    fun `a count above the accepted one stops the change and carries the count`() {
        assertAsked(Wiring(), acceptedLosses = 0, count = 2)
    }

    @Test
    fun `a count that has grown above the accepted one stops the change again`() {
        val w = Wiring()
        assertAsked(w, acceptedLosses = 0, count = 2)
        assertAsked(w, acceptedLosses = 2, count = 3)
        w.queueChange(2)
        assertEquals(2, w.change(3))
        assertEquals(3, w.service.lastLostResults)
    }

    @Test
    fun `a count below the accepted one lets the change through`() {
        val w = Wiring()
        w.answer = { 1 }
        w.queueChange(2)
        assertEquals(2, w.change(3))
        assertEquals(1, w.service.lastLostResults)
    }

    @Test
    fun `a fault that can pass stops a change with accepted losses`() {
        val w = Wiring()
        w.answer = { null }
        w.queueSalt()
        assertThrows(WaitingCopiesFailure::class.java) { w.change(5) }
        assertKeysStored(w.rig, 1)
    }

    @Test
    fun `while the question is open the arrays are wiped and the lock is free`() {
        val w = Wiring()
        w.answer = { 1 }
        w.queueSalt()
        val old = "old-phrase-of-ada".toCharArray()
        val fresh = "new-phrase-of-ada".toCharArray()
        assertThrows(LostResultsNotAccepted::class.java) { w.service.changePassword(old, fresh) }
        assertTrue("the old password array is not zeroed", old.all { it == '\u0000' })
        assertTrue("the new password array is not zeroed", fresh.all { it == '\u0000' })

        w.rig.http.answer(204, "")
        var signedOut: Boolean? = null
        val other = Thread { signedOut = w.service.signOutDevice(7L) }.apply { isDaemon = true }
        other.start()
        other.join(5_000)
        assertEquals("another thread could not take the service's lock", true, signedOut)
    }

    @Test
    fun `a held previous key never runs the step`() {
        val w = Wiring { rig ->
            object : CredentialVault by rig.credentials {
                override fun readKeys(): StoredAccountKeys? =
                    rig.credentials.readKeys()?.let {
                        StoredAccountKeys(it.keys, it.keyVersion, DataEncryptionKey(keyPattern(32, 0x44)), 0)
                    }
            }
        }
        val failure = assertThrows(AuthFailure::class.java) { w.change() }
        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, failure.reason)
        assertEquals(0, w.calls)
    }

    @Test
    fun `no stored session never runs the step`() {
        val w = Wiring()
        w.rig.sessions.clear()
        assertNull(w.change())
        assertEquals(0, w.calls)
    }

    @Test
    fun `both password arrays are wiped when the step stops the change`() {
        val w = Wiring()
        w.answer = { null }
        w.queueSalt()
        val old = "old-phrase-of-ada".toCharArray()
        val fresh = "new-phrase-of-ada".toCharArray()
        assertThrows(WaitingCopiesFailure::class.java) { w.service.changePassword(old, fresh) }
        assertTrue("the old password array is not zeroed", old.all { it == '\u0000' })
        assertTrue("the new password array is not zeroed", fresh.all { it == '\u0000' })
    }

    @Test
    fun `without a step the change sends its two requests and reports none`() {
        val rig = KeyRig()
        rig.queueBootstrap()
        rig.login()
        val before = rig.http.requests.size
        rig.http.answer(200, saltReplyBody())
        rig.http.answer(200, keysReplyBody(2))
        val service = rig.service()
        assertEquals(2, service.changePassword("old-phrase-of-ada".toCharArray(), "new-phrase-of-ada".toCharArray()))
        assertEquals(listOf(SALT_URL, COPIES_CHANGE_URL), rig.urls().drop(before))
        assertEquals(0, service.lastLostResults)
    }
}
