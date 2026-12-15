package dev.breaker.dictation.auth.client

import dev.breaker.shared.api.LoginResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The account notices pass-through: the two dates a login reply names, published as epoch
 * milliseconds, with a date the device cannot read reported as null so the login still completes.
 * The module never composes the words; the wording belongs to the app and the project owner.
 */
class AccountNoticesTest {
    @Test
    fun `timeOf reads an ISO-8601 instant as epoch milliseconds`() {
        assertEquals(1767225600000L, AccountNotices.timeOf("2026-01-01T00:00:00Z"))
        assertEquals(1767312000000L, AccountNotices.timeOf("2026-01-02T00:00:00Z"))
    }

    @Test
    fun `timeOf a null text is null`() {
        assertNull(AccountNotices.timeOf(null))
    }

    @Test
    fun `timeOf a blank text is null`() {
        assertNull(AccountNotices.timeOf(""))
        assertNull(AccountNotices.timeOf("   "))
    }

    @Test
    fun `timeOf a text that is not a date is null`() {
        assertNull(AccountNotices.timeOf("not-a-date"))
        assertNull(AccountNotices.timeOf("garbage"))
    }

    @Test
    fun `timeOf a date too far from today to fit in milliseconds is null and never throws`() {
        assertNull(AccountNotices.timeOf("+1000000000-12-31T23:59:59Z"))
        assertNull(AccountNotices.timeOf("-1000000000-01-01T00:00:00Z"))
    }

    @Test
    fun `of reads both dates off a reply`() {
        val reply = loginResponse(resetAt = "2026-01-01T00:00:00Z", rekeyedAt = "2026-01-02T00:00:00Z")
        assertEquals(AccountNotices(1767225600000L, 1767312000000L), AccountNotices.of(reply))
    }

    @Test
    fun `of with no dates gives no notices`() {
        assertEquals(AccountNotices.NONE, AccountNotices.of(loginResponse(resetAt = null, rekeyedAt = null)))
    }

    @Test
    fun `of with one unreadable date keeps the other`() {
        val reply = loginResponse(resetAt = "2026-01-01T00:00:00Z", rekeyedAt = "not-a-date")
        assertEquals(AccountNotices(1767225600000L, null), AccountNotices.of(reply))
    }

    @Test
    fun `NONE carries no dates`() {
        assertNull(AccountNotices.NONE.resetAtMillis)
        assertNull(AccountNotices.NONE.rekeyedAtMillis)
    }

    @Test
    fun `the last account notices are the ones the login reply named`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.http.answer(
            200,
            """{"token":"tok-1","role":"user","key_version":0,"account_id":1,"reset_at":"2026-01-01T00:00:00Z","rekeyed_at":"2026-01-02T00:00:00Z"}""",
        )
        val svc = rig.service()
        svc.login("ada", testPassword())
        assertEquals(AccountNotices(1767225600000L, 1767312000000L), svc.lastAccountNotices)
    }

    @Test
    fun `the last account notices are none when the reply names no dates`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.answerLoginOk()
        val svc = rig.service()
        svc.login("ada", testPassword())
        assertEquals(AccountNotices.NONE, svc.lastAccountNotices)
    }

    @Test
    fun `a login completes when the reply carries a date this device cannot read`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.http.answer(
            200,
            """{"token":"tok-1","role":"user","key_version":0,"account_id":1,"reset_at":"not-a-date","rekeyed_at":"2026-01-02T00:00:00Z"}""",
        )
        val svc = rig.service()
        val session = svc.login("ada", testPassword())
        assertNotNull(session)
        assertEquals(AccountNotices(null, 1767312000000L), svc.lastAccountNotices)
    }
}

private fun loginResponse(resetAt: String?, rekeyedAt: String?) = LoginResponse(
    token = "tok-1",
    role = "user",
    wrappedDek = null,
    wrappedBoxPrivkey = null,
    boxPubkey = null,
    keyVersion = 0,
    prevWrappedDek = null,
    resetAt = resetAt,
    rekeyedAt = rekeyedAt,
    accountId = 1,
)
