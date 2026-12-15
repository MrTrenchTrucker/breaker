package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Each account_id shape the login body must hold, or the existing decode path refuses it. */
class ResponseDecoderAccountIdTest {

    private fun bodyWith(accountIdMember: String): String {
        val member = if (accountIdMember.isEmpty()) "" else ",\"account_id\":" + accountIdMember
        return "{\"token\":\"tok-1\",\"role\":\"user\",\"wrapped_dek\":null," +
            "\"wrapped_box_privkey\":null,\"box_pubkey\":null,\"key_version\":0" +
            ",\"prev_wrapped_dek\":null,\"reset_at\":null,\"rekeyed_at\":null" + member + "}"
    }

    private fun refusedFamily(body: String): String {
        return assertThrows(AuthDecodeException::class.java) {
            AuthDecoder.parseLogin(body)
        }.family
    }

    @Test
    fun `a login body without account_id is refused as account_id_missing`() {
        assertEquals("missing account_id carries ACCOUNT_ID_MISSING",
            "ACCOUNT_ID_MISSING", refusedFamily(bodyWith("")))
    }

    @Test
    fun `a login body with a string account_id is refused as type`() {
        assertEquals("a string account_id carries TYPE",
            "TYPE", refusedFamily(bodyWith("\"1\"")))
    }

    @Test
    fun `a login body with account_id zero is refused as construct`() {
        assertEquals("account_id zero carries CONSTRUCT",
            "CONSTRUCT", refusedFamily(bodyWith("0")))
    }
}