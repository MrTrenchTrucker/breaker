package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.KeyBundle
import dev.breaker.server.syncapi.accounts.StoreKeysResult
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The login answer carries the account id of the account that signed in. */
internal class AuthLoginResponseAccountIdTest : AuthKeysRouteTestBase() {

    private fun loginAs(name: String, seed: Int): Reply {
        val verifier = KeyPatterns.text(AccountFixtures.verifierBytes(seed))
        return postTo("/v1/auth/login", null, """{"username":"$name","auth_verifier":"$verifier"}""")
    }

    /** The raw JSON text of one top-level member: a quoted string, null or a number. */
    private fun memberOf(body: String, name: String): String {
        val marker = "\"$name\":"
        val start = body.indexOf(marker)
        check(start >= 0) { "sync-api test helper: member $name is missing from the body" }
        val from = start + marker.length
        var end = from
        while (end < body.length && body[end] != ',' && body[end] != '}') end++
        return body.substring(from, end)
    }

    private fun storeKeys(accountId: Long, keys: KeyBundle) {
        val result = runBlocking { accountStore.storeKeys(accountId, keys) }
        if (result !is StoreKeysResult.Stored) {
            throw AssertionError("sync-api: expected Stored in the set-up but got $result")
        }
    }

    private fun storeBase(accountId: Long) {
        storeKeys(accountId, KeyBundle(wrappedDekBytes, wrappedBoxPrivkeyBytes, boxPubkeyBytes))
    }

    private fun okBody(name: String, seed: Int): String {
        val reply = loginAs(name, seed)
        assertEquals("sync-api: login status", HttpStatusCode.OK, reply.status)
        return reply.body
    }

    @Test
    fun `login answers the account id of the signed-in account`() {
        val alice = register("alice", 1)
        storeBase(alice)
        val bob = register("bob", 2)
        storeBase(bob)
        val aliceBody = okBody("alice", 1)
        val bobBody = okBody("bob", 2)
        assertTrue("sync-api: the alice login body holds an account_id member",
            aliceBody.contains("\"account_id\":"))
        assertTrue("sync-api: the bob login body holds an account_id member",
            bobBody.contains("\"account_id\":"))
        assertEquals("sync-api: alice account_id", alice.toString(), memberOf(aliceBody, "account_id"))
        assertEquals("sync-api: bob account_id", bob.toString(), memberOf(bobBody, "account_id"))
    }
}