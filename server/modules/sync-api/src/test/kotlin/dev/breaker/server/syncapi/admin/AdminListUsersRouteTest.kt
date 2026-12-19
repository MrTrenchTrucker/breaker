package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.escapeJsonString
import dev.breaker.server.syncapi.tokens.AgentScope
import dev.breaker.server.syncapi.tokens.IssuedToken
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests for [adminListUsersRoute]: `GET /v1/admin/users`.
 *
 * Mirrors AdminRegistrationOpenRouteTest against the users listing. The first registered
 * account is the admin; the rest are plain users. The route answers only username and
 * role, so these tests also pin that no secret reaches the body.
 *
 * The accounts table CHECK rejects any user name outside `[A-Za-z0-9._-]`, so a name with a
 * JSON metacharacter cannot be stored. The escaping of such a name is therefore pinned at the
 * `escapeJsonString` the route uses (defense in depth), not by storing an un-storable name.
 */
internal class AdminListUsersRouteTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var tokenStore: TokenStore
    private lateinit var accountStore: AccountStore

    @Before
    fun setUp() {
        temp = openTemp()
        tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        accountStore = AccountFixtures.newStore(temp)
    }

    // ---------- helpers ----------

    private fun register(name: String, seed: Int) = TokenFixtures.register(temp, name, seed)

    private fun session(accountId: Long): IssuedToken =
        TokenFixtures.issuedOf(runBlocking { tokenStore.issueSession(accountId) })

    private fun agent(accountId: Long, scope: AgentScope): IssuedToken =
        TokenFixtures.issuedOf(runBlocking { tokenStore.issueAgent(accountId, scope, "agent-label", null) })

    private fun bearer(token: IssuedToken): String = "Bearer " + token.secret.reveal()

    /** Runs the block against an application that has only the route under test installed. */
    private fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application { adminListUsersRoute(tokenStore, accountStore) }
            block()
        }
    }

    /** Registers an admin (alice) plus `count - 1` plain users, zero-padded so username_lower order is numeric. */
    private fun registerAdminAndUsers(count: Int): List<Long> {
        val ids = ArrayList<Long>()
        ids.add(register("alice", 1).accountId)
        for (i in 0 until count - 1) {
            ids.add(register("user%03d".format(i), i + 2).accountId)
        }
        return ids
    }

    private fun userCount(body: String): Int = body.split("\"username\":").size - 1

    // ---------- refusals ----------

    @Test
    fun `GET without Authorization returns 401`() {
        register("alice", 1)
        withApp {
            val response = client.get("/v1/admin/users")
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET with a malformed Authorization header returns 401`() {
        register("alice", 1)
        withApp {
            val response = client.get("/v1/admin/users") {
                header("Authorization", "Basic not-a-bearer-token")
            }
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET with a plain user session token returns 403`() {
        val admin = register("alice", 1)
        val bob = register("bob", 2)
        withApp {
            val response = client.get("/v1/admin/users") {
                header("Authorization", bearer(session(bob.accountId)))
            }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET with an agent token whose scope is not admin returns 403`() {
        val admin = register("alice", 1)
        withApp {
            val response = client.get("/v1/admin/users") {
                header("Authorization", bearer(agent(admin.accountId, AgentScope.TRANSCRIBE)))
            }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `401 precedes 403 - a missing token is 401 and a plain user token is 403, never swapped`() {
        val admin = register("alice", 1)
        val user = register("bob", 2)
        withApp {
            val noToken = client.get("/v1/admin/users")
            assertEquals("missing token must be 401, not 403", HttpStatusCode.Unauthorized, noToken.status)

            val userToken = client.get("/v1/admin/users") {
                header("Authorization", bearer(session(user.accountId)))
            }
            assertEquals("a valid non-admin token must be 403, not 401", HttpStatusCode.Forbidden, userToken.status)
        }
    }

    // ---------- success ----------

    @Test
    fun `GET with an admin returns the users ordered by username_lower, not insertion order`() {
        // Registration order zoe, alice, bob differs from username_lower order alice, bob, zoe,
        // so an id-order bug shows here as a red body.
        val adminId = register("zoe", 1).accountId
        register("alice", 2)
        register("bob", 3)
        withApp {
            val response = client.get("/v1/admin/users") {
                header("Authorization", bearer(session(adminId)))
            }
            assertEquals("status", HttpStatusCode.OK, response.status)
            val expected = """{"users":[{"username":"alice","role":"user"},{"username":"bob","role":"user"},{"username":"zoe","role":"admin"}],"truncated":false}"""
            assertEquals("body", expected, response.bodyAsText())
        }
    }

    @Test
    fun `exactly 500 users is not truncated and returns all 500`() {
        val ids = registerAdminAndUsers(500)
        withApp {
            val body = client.get("/v1/admin/users") {
                header("Authorization", bearer(session(ids[0])))
            }.bodyAsText()
            assertTrue("truncated must be false", body.contains("\"truncated\":false"))
            assertEquals("500 users returned", 500, userCount(body))
            assertTrue("first is the admin", body.contains("\"username\":\"alice\""))
            assertTrue("last is user498", body.contains("\"username\":\"user498\""))
        }
    }

    @Test
    fun `501 users truncates to 500 and sets truncated`() {
        val ids = registerAdminAndUsers(501)
        withApp {
            val body = client.get("/v1/admin/users") {
                header("Authorization", bearer(session(ids[0])))
            }.bodyAsText()
            assertTrue("truncated must be true", body.contains("\"truncated\":true"))
            assertEquals("only 500 returned", 500, userCount(body))
            assertTrue("first is the admin", body.contains("\"username\":\"alice\""))
            assertTrue("500th is user498", body.contains("\"username\":\"user498\""))
            assertFalse("user499 must be excluded", body.contains("\"username\":\"user499\""))
        }
    }

    // ---------- store failure ----------

    @Test
    fun `a store failure answers 503 with the plain body and no exception text`() {
        val admin = register("alice", 1)
        val adminSession = session(admin.accountId)
        temp.closeKeepingFiles()
        withApp {
            val response = client.get("/v1/admin/users") {
                header("Authorization", bearer(adminSession))
            }
            assertEquals("status", HttpStatusCode.ServiceUnavailable, response.status)
            val body = response.bodyAsText()
            assertEquals("body", SERVICE_UNAVAILABLE_BODY, body)
            assertFalse("exception text must not leak", body.contains("IllegalStateException"))
        }
    }

    // ---------- store failure: listAccounts catch, auth succeeds ----------

    @Test
    fun `a listAccounts failure after a valid admin token answers 503 through the list catch`() {
        val admin = register("alice", 1)
        val adminSession = session(admin.accountId)
        // A separate store on its own closed database: the token store stays open so
        // auth succeeds, and only the listAccounts call fails, reaching the route's
        // listAccounts catch. If that catch is removed the exception escapes as a
        // non-503 and this test goes red.
        val brokenTemp = openTemp()
        val brokenStore = AccountFixtures.newStore(brokenTemp)
        brokenTemp.closeKeepingFiles()
        testApplication {
            application { adminListUsersRoute(tokenStore, brokenStore) }
            val response = client.get("/v1/admin/users") {
                header("Authorization", bearer(adminSession))
            }
            assertEquals("status", HttpStatusCode.ServiceUnavailable, response.status)
            val body = response.bodyAsText()
            assertEquals("body", SERVICE_UNAVAILABLE_BODY, body)
            assertFalse("exception text must not leak", body.contains("IllegalStateException") || body.contains("closed"))
        }
    }

    // ---------- no secrets ----------

    @Test
    fun `the body carries no password hash, salt or token`() {
        val admin = register("alice", 1)
        register("bob", 2)
        val aliceHash = AccountFixtures.hex(AccountFixtures.bytesColumn(temp, "verifier_hash", "alice"))
        val bobHash = AccountFixtures.hex(AccountFixtures.bytesColumn(temp, "verifier_hash", "bob"))
        val aliceSalt = AccountFixtures.hex(AccountFixtures.bytesColumn(temp, "salt", "alice"))
        val bobSalt = AccountFixtures.hex(AccountFixtures.bytesColumn(temp, "salt", "bob"))
        withApp {
            val body = client.get("/v1/admin/users") {
                header("Authorization", bearer(session(admin.accountId)))
            }.bodyAsText()
            assertFalse("alice verifier hash leaked", body.contains(aliceHash))
            assertFalse("bob verifier hash leaked", body.contains(bobHash))
            assertFalse("alice salt leaked", body.contains(aliceSalt))
            assertFalse("bob salt leaked", body.contains(bobSalt))
            assertFalse("verifier_hash key leaked", body.contains("verifier_hash"))
            assertFalse("wrapped key material leaked", body.contains("wrapped_dek") || body.contains("wrapped_box_privkey"))
            assertFalse("token secret leaked", body.contains("secret") || body.contains("token"))
        }
    }

    // ---------- escaping ----------

    @Test
    fun `escapeJsonString escapes a username with a quote backslash and control character`() {
        // The accounts CHECK forbids storing such a name, so the route's escape function is
        // pinned directly: whatever reaches it as a username must come back as valid JSON.
        val nasty = "a\"b\\c\u0001d"
        val escaped = escapeJsonString(nasty)
        assertEquals(
            "exact escaping of quote, backslash and U+0001",
            "\"a\\\"b\\\\c\\u0001d\"",
            escaped,
        )
        assertTrue("wrapped in double quotes", escaped.startsWith("\"") && escaped.endsWith("\""))
    }
}
