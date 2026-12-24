package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHANGE_ENDPOINT = BASE_URL + "/v1/auth/change-password"
private const val CURRENT_TEXT = "old-pass-phrase-of-ada"
private const val ELEVEN = "abcdefghijk"
private const val TWELVE = "abcdefghijkl"

/** The length rule of a password change: what a too short new password leaves alone, and what passes. */
class ChangePasswordLengthTest {
    /** A key store that counts its reads and hands every call on. */
    private class ReadCountingVault(private val inner: CredentialVault) : CredentialVault by inner {
        var reads = 0

        override fun readKeys(): StoredAccountKeys? {
            reads += 1
            return inner.readKeys()
        }
    }

    /** A rig that signed in and holds keys at version 1, with a service whose key reads are counted. */
    private class SignedIn {
        val rig = KeyRig()
        val keys = ReadCountingVault(rig.credentials)
        val service = ServerAuthService(
            baseUrl = { rig.rig.base },
            http = rig.http,
            keyDerivation = rig.derive,
            vault = rig.sessions,
            keyPorts = AccountKeyPorts(rig.accountKeys, rig.crypto, keys),
            saltSource = { rig.rig.salt },
        )

        init {
            rig.queueBootstrap()
            rig.login()
        }

        fun queueChange() {
            rig.rig.answerSaltOk()
            rig.http.answer(200, keysReplyBody(2))
        }
    }

    private fun assertRefusedUntouched(replacement: CharArray) {
        val seat = SignedIn()
        // An answer is ready, so a request that does go out is counted and not failed.
        seat.rig.rig.answerSaltOk()
        val requestsBefore = seat.rig.http.requests.size
        val recordBefore = seat.rig.sessions.stored
        val sessionCallsBefore = seat.rig.sessions.calls.size
        val storeCallsBefore = seat.rig.credentials.calls.size
        val readsBefore = seat.keys.reads

        val failure = assertThrows(AuthFailure::class.java) {
            seat.service.changePassword(CURRENT_TEXT.toCharArray(), replacement)
        }

        assertEquals(AuthFailureReason.WEAK_PASSWORD, failure.reason)
        assertEquals("The password is too short.", failure.message)
        assertEquals("a request was sent", requestsBefore, seat.rig.http.requests.size)
        assertEquals("the keys were read", readsBefore, seat.keys.reads)
        assertEquals("the session store was used", sessionCallsBefore, seat.rig.sessions.calls.size)
        assertEquals(recordBefore, seat.rig.sessions.stored)
        assertEquals(storeCallsBefore, seat.rig.credentials.calls.size)
        assertKeysStored(seat.rig, 1)
    }

    @Test
    fun `a new password of eleven characters is refused and nothing is sent`() {
        assertRefusedUntouched(ELEVEN.toCharArray())
    }

    @Test
    fun `an empty new password is refused and nothing is sent`() {
        assertRefusedUntouched(CharArray(0))
    }

    @Test
    fun `a new password of twelve characters is taken`() {
        val seat = SignedIn()
        val before = seat.rig.http.requests.size
        seat.queueChange()

        assertEquals(2, seat.service.changePassword(CURRENT_TEXT.toCharArray(), TWELVE.toCharArray()))

        assertEquals(listOf(SALT_URL, CHANGE_ENDPOINT), seat.rig.urls().drop(before))
        assertKeysStored(seat.rig, 2)
    }

    @Test
    fun `eleven characters are refused also when one of them takes two units`() {
        // Ten characters and one outside the basic plane: 12 units, 11 code points.
        val replacement = "abcdefghij\ud83d\ude00".toCharArray()
        assertEquals(12, replacement.size)

        assertRefusedUntouched(replacement)
    }

    @Test
    fun `a short old password is no reason to refuse`() {
        val seat = SignedIn()
        seat.queueChange()

        assertEquals(2, seat.service.changePassword("pw".toCharArray(), TWELVE.toCharArray()))
    }

    @Test
    fun `both password arrays are wiped when the new password is too short`() {
        val seat = SignedIn()
        val current = CURRENT_TEXT.toCharArray()
        val replacement = ELEVEN.toCharArray()

        assertThrows(AuthFailure::class.java) { seat.service.changePassword(current, replacement) }

        assertTrue("the old password array was not wiped", current.all { it == '\u0000' })
        assertTrue("the new password array was not wiped", replacement.all { it == '\u0000' })
    }

    @Test
    fun `both password arrays are wiped when the new password is long enough`() {
        val seat = SignedIn()
        seat.queueChange()
        val current = CURRENT_TEXT.toCharArray()
        val replacement = TWELVE.toCharArray()

        seat.service.changePassword(current, replacement)

        assertTrue("the old password array was not wiped", current.all { it == '\u0000' })
        assertTrue("the new password array was not wiped", replacement.all { it == '\u0000' })
    }
}
