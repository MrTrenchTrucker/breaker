package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.syncApiModule
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport.UNAVAILABLE_BODY
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SETUP_PATH = "/v1/auth/setup"

/**
 * `GET /v1/auth/setup` tells a visitor without a sign-in two things, whether the server waits for its first account and
 * whether registration is open, and nothing else about the accounts. It has a limit of its own, which fails closed.
 */
internal class AuthSetupRouteTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var accounts: AccountStore

    private val refusalBody = """{"error":"rate_limited","message":"Too many requests."}"""

    @Before
    fun setUp() {
        temp = openTemp()
        accounts = AccountFixtures.newStore(temp)
    }

    private fun addAccount(name: String, seed: Int) {
        AccountFixtures.registered(
            runBlocking {
                accounts.register(name, AccountFixtures.salt(seed), AccountFixtures.validKdf, 1, AccountFixtures.verifier(seed))
            },
        )
    }

    private fun openRegistration(open: Boolean) {
        runBlocking { accounts.settings.setRegistrationOpenEnabled(open) }
    }

    /** The source address is played by the test header X-Test-Peer. */
    private fun countersOn(database: TempDatabase): RateLimitCounterStore =
        RateLimitCounterStore(
            database.db,
            AccountFixtures.fixedClock,
            peerOf = { call -> call.request.headers["X-Test-Peer"].orEmpty() },
        )

    private fun withRoute(counters: RateLimitCounterStore?, block: suspend ApplicationTestBuilder.() -> Unit) {
        runBlocking {
            testApplication {
                application { routing { authSetupRoute(accounts, counters) } }
                block()
            }
        }
    }

    private suspend fun ApplicationTestBuilder.ask(peer: String): HttpResponse =
        client.get(SETUP_PATH) { header("X-Test-Peer", peer) }

    /** The body of one answered question, with no limit in the way. */
    private fun answer(): String {
        var body = ""
        withRoute(null) {
            val reply = ask("a")
            assertEquals("sync-api: setup status", HttpStatusCode.OK, reply.status)
            assertTrue("sync-api: setup content type", reply.headers["Content-Type"].orEmpty().startsWith("application/json"))
            body = reply.bodyAsText()
        }
        return body
    }

    private fun addCounterRow(route: String, address: String, count: Int, database: TempDatabase = temp) {
        inTransaction(database) { connection ->
            connection.prepareStatement(
                "INSERT INTO rate_limit_counters (route, address, count, window_start_ms) VALUES (?, ?, ?, ?)",
            ).use { statement ->
                statement.setString(1, route)
                statement.setString(2, address)
                statement.setInt(3, count)
                statement.setLong(4, AccountFixtures.FIXED_MILLIS)
                statement.executeUpdate()
            }
        }
    }

    private fun counterOf(route: String, address: String): Long =
        inTransaction(temp) { connection ->
            connection.prepareStatement("SELECT count FROM rate_limit_counters WHERE route = ? AND address = ?").use { statement ->
                statement.setString(1, route)
                statement.setString(2, address)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else -1L }
            }
        }

    private suspend fun assertRefusedAsLimit(claim: String, reply: HttpResponse) {
        assertEquals("sync-api: $claim status", HttpStatusCode.TooManyRequests, reply.status)
        assertEquals("sync-api: $claim body", refusalBody, reply.bodyAsText())
        val wait = reply.headers["Retry-After"]?.toIntOrNull()
        assertTrue("sync-api: $claim Retry-After is ${reply.headers["Retry-After"]}", wait != null && wait in 1..3600)
    }

    private suspend fun assertUnavailable(claim: String, reply: HttpResponse) {
        assertEquals("sync-api: $claim status", HttpStatusCode.ServiceUnavailable, reply.status)
        assertEquals("sync-api: $claim body", UNAVAILABLE_BODY, reply.bodyAsText())
    }

    @Test
    fun `an empty server says that it needs its first account and gives the switch as it is`() {
        assertEquals("sync-api: no account, no switch", """{"needs_first_account":true,"registration_open":false}""", answer())
        openRegistration(true)
        assertEquals("sync-api: no account, switch on", """{"needs_first_account":true,"registration_open":true}""", answer())
    }

    @Test
    fun `with an account the answer says whether registration is open`() {
        addAccount("alice", 1)
        assertEquals("sync-api: one account, no switch", """{"needs_first_account":false,"registration_open":false}""", answer())
        openRegistration(true)
        assertEquals("sync-api: one account, switch on", """{"needs_first_account":false,"registration_open":true}""", answer())
        openRegistration(false)
        assertEquals("sync-api: one account, switch off", """{"needs_first_account":false,"registration_open":false}""", answer())
    }

    @Test
    fun `the answer is the same for one account and for three and names nobody`() {
        val names = listOf("alice", "bob", "carol")
        addAccount(names[0], 1)
        val one = answer()
        addAccount(names[1], 2)
        addAccount(names[2], 3)
        assertEquals("sync-api: control, three accounts are there", 3L, AccountFixtures.accountCount(temp))
        val three = answer()
        assertEquals("sync-api: the answer does not move with the number of accounts", one, three)
        for (name in names) assertFalse("sync-api: the answer names $name", three.contains(name))
    }

    @Test
    fun `the sixty first look from one address is refused and register keeps its own count`() {
        addCounterRow("register", "a", 4)
        withRoute(countersOn(temp)) {
            repeat(60) { assertEquals("sync-api: look $it passes", HttpStatusCode.OK, ask("a").status) }
            assertRefusedAsLimit("the sixty first look", ask("a"))
            assertEquals("sync-api: another address gets its answer", HttpStatusCode.OK, ask("b").status)
        }
        assertEquals("sync-api: the looks are counted under their own name", 60L, counterOf("setup", "a"))
        assertEquals("sync-api: the count of register is not touched", 4L, counterOf("register", "a"))
    }

    @Test
    fun `the total of 1200 refuses a look from a new address`() {
        addCounterRow("setup", RateLimitCounterStore.GLOBAL_ADDRESS, 1199)
        withRoute(countersOn(temp)) {
            assertEquals("sync-api: look 1200 passes", HttpStatusCode.OK, ask("a").status)
            assertRefusedAsLimit("look 1201", ask("b"))
        }
    }

    @Test
    fun `a refused look never reaches the account store`() {
        val other = openTemp()
        addCounterRow("setup", "a", 60, other)
        temp.db.close()
        withRoute(countersOn(other)) {
            assertUnavailable("control, a look that passes the limit reaches the failed store", ask("b"))
            assertRefusedAsLimit("a refused look with the account store down", ask("a"))
        }
    }

    @Test
    fun `a limit that cannot be checked answers the fixed 503`() {
        val down = openTemp()
        val counters = countersOn(down)
        down.db.close()
        withRoute(counters) { assertUnavailable("setup with the limit store down", ask("a")) }
    }

    @Test
    fun `an account store that fails answers the fixed 503`() {
        assertEquals("sync-api: control, the store answers", """{"needs_first_account":true,"registration_open":false}""", answer())
        temp.db.close()
        withRoute(null) { assertUnavailable("setup with the account store down", ask("a")) }
    }

    @Test
    fun `the public module limits the setup route per address`() {
        val tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        runBlocking {
            testApplication {
                application {
                    syncApiModule(
                        accounts,
                        tokens,
                        SyncRouteTestSupport.newStore(temp),
                        HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                    )
                }
                repeat(60) { assertEquals("sync-api: look $it passes", HttpStatusCode.OK, client.get(SETUP_PATH).status) }
                assertRefusedAsLimit("the sixty first look through the module", client.get(SETUP_PATH))
            }
        }
    }
}
