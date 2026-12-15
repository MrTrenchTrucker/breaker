package dev.breaker.shared.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The account_id bound of the shared LoginResponse: below one refuses, one builds and holds. */
class LoginResponseAccountIdTest {

    @Test
    fun `LoginResponse with an accountId below one refuses`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            LoginResponse(
                token = "t",
                role = "admin",
                wrappedDek = null,
                wrappedBoxPrivkey = null,
                boxPubkey = null,
                keyVersion = 0,
                prevWrappedDek = null,
                resetAt = null,
                rekeyedAt = null,
                accountId = 0,
            )
        }
        assertTrue("the message names accountId: ${e.message}", e.message!!.contains("accountId"))
    }

    @Test
    fun `LoginResponse with accountId one builds and holds the id`() {
        val resp = LoginResponse(
            token = "t",
            role = "admin",
            wrappedDek = null,
            wrappedBoxPrivkey = null,
            boxPubkey = null,
            keyVersion = 0,
            prevWrappedDek = null,
            resetAt = null,
            rekeyedAt = null,
            accountId = 1,
        )
        assertEquals("the id is held as given", 1L, resp.accountId)
    }
}