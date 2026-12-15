package dev.breaker.server.syncapi.auth

import io.ktor.http.HttpStatusCode
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Completing a reset answers the account id of the reset account. */
internal class CompleteResetCarriesAccountIdTest : ResetRouteTestBase() {

    @Test
    fun `completing a reset answers the account id of the reset account`() {
        val adminText = startAdmin()
        val alice = keyedAccount("Alice", 2)
        runSql(temp, "UPDATE accounts SET rekeyed_at = ${KeyPatterns.REKEYED_AT_MS} WHERE id = $alice")
        clock.advance(Duration.ofMinutes(5))
        val code = resetAs(adminText, "ALICE")
        val reply = postComplete("ALICE", code)
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertTrue("sync-api: the completion body holds an account_id member",
            reply.body.contains("\"account_id\":"))
        assertEquals("sync-api: account_id value", alice.toString(), rawMember(reply.body, "account_id"))
    }
}