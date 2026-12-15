package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Test

/** The hand-off exchange answer carries the reply's account id onto its session. */
class ExchangeAnswerCarriesIdTest {

    @Test
    fun `the exchange answer carries the reply's account id`() {
        val members = goodMembers()
        members["account_id"] = "9"
        val answer = ExchangeDecoder.parseExchange(bodyOf(members))
        assertEquals(9L, answer.session.accountId)
    }

    @Test
    fun `the kept id is the session's account id`() {
        val answer = ExchangeDecoder.parseExchange(bodyOf(goodMembers()))
        assertEquals(7L, answer.session.accountId)
    }
}