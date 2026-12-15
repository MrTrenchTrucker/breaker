package dev.breaker.dictation.auth.client

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A legacy stored record yields no session and raises nothing. The phone is not signed in: the
 * addressed session and the session are both null, so the app sees no live session and never
 * starts its sync collaborators for it. Reading them must not throw -- a legacy record must not
 * raise sync -- and the identity behind it is Unknown, never a guessed account.
 */
class ServerAuthServiceLegacyNoSessionTest {

    private val server = BASE_URL

    /** The six legacy member names with valid values, in the order SessionRecord.encode writes. */
    private val six =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$server\"}"

    private fun legacyService(): ServerAuthService {
        val rig = Rig()
        rig.vault.stored = six
        return rig.service()
    }

    @Test
    fun `a legacy record gives no addressed session and no session`() {
        val service = legacyService()
        assertNull("a legacy record must give no addressed session", service.currentAddressedSession())
        assertNull("a legacy record must give no session", service.currentSession())
    }

    @Test
    fun `a legacy record is an unknown identity and reading it never throws`() {
        val service = legacyService()
        assertNull(service.currentAddressedSession())
        assertNull(service.currentSession())
        assertSame("the legacy identity is unknown", PreviousIdentity.Unknown, service.previousIdentity())
    }
}