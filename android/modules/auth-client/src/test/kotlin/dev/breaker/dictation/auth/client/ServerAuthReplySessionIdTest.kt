package dev.breaker.dictation.auth.client

import dev.breaker.shared.api.LoginResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/** The login reply's account id is carried onto the session the reply builds. */
class ServerAuthReplySessionIdTest {

    private fun login(accountId: Long) = LoginResponse(
        token = "tok-1",
        role = "user",
        wrappedDek = null,
        wrappedBoxPrivkey = null,
        boxPubkey = null,
        keyVersion = 0,
        prevWrappedDek = null,
        resetAt = null,
        rekeyedAt = null,
        accountId = accountId,
    )

    @Test
    fun `the session carries the login reply's account id`() {
        assertEquals(42L, ServerAuthReplies.session("ada", login(42L)).accountId)
    }

    @Test
    fun `a different account id is carried unchanged`() {
        assertEquals(7L, ServerAuthReplies.session("ada", login(7L)).accountId)
    }
}