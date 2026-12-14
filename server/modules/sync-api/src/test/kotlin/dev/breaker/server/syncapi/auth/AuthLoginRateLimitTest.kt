package dev.breaker.server.syncapi.auth

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.accounts.RateLimitCounterStore
import dev.breaker.server.syncapi.accounts.parseTrustedProxies
import dev.breaker.server.syncapi.accounts.xffKey
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.syncApiModule
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The per-address limit of POST /v1/auth/login (ADR-041 Update "login"): 20 per address and 240 from all addresses
// together in a fixed 60 second window. The source address is played by the test header X-Test-Peer (the seam of the
// counter store); the default seam is the socket peer.
internal class AuthLoginRateLimitTest : TempDatabaseTest() {

    private class StepClock(var nowMs: Long) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
    }

    private lateinit var temp: TempDatabase
    private lateinit var accounts: AccountStore
    private lateinit var tokens: TokenStore
    private val clock = StepClock(0)

    private val refusalBody = """{"error":"rate_limited","message":"Too many requests."}"""

    @Before
    fun setUp() {
        temp = openTemp()
        accounts = AccountFixtures.newStore(temp)
        tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        runBlocking {
            accounts.register("driver", AccountFixtures.salt(1), AccountFixtures.validKdf, 1, AccountFixtures.verifier(1))
        }
    }

    private fun playedPeers(): RateLimitCounterStore =
        RateLimitCounterStore(temp.db, clock, peerOf = { call -> call.request.headers["X-Test-Peer"].orEmpty() })

    private fun withLogin(counters: RateLimitCounterStore, block: suspend ApplicationTestBuilder.() -> Unit) {
        runBlocking {
            testApplication {
                application { authLoginRoute(accounts, tokens, counters) }
                block()
            }
        }
    }

    private fun loginBody(name: String, seed: Int): String =
        """{"username":"$name","auth_verifier":"${Base64.getEncoder().encodeToString(AccountFixtures.verifierBytes(seed))}"}"""

    private suspend fun ApplicationTestBuilder.login(
        peer: String?,
        name: String = "driver",
        seed: Int = 1,
        forwarded: String? = null,
    ): HttpResponse =
        client.post("/v1/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(loginBody(name, seed))
            if (peer != null) header("X-Test-Peer", peer)
            if (forwarded != null) header("X-Forwarded-For", forwarded)
        }

    private fun counterOf(address: String): Long = runBlocking {
        temp.db.transaction<Long> { connection ->
            connection.prepareStatement("SELECT count FROM rate_limit_counters WHERE route = ? AND address = ?").use { statement ->
                statement.setString(1, "login")
                statement.setString(2, address)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else -1L }
            }
        }
    }

    private suspend fun assertRefusedAsLimit(claim: String, reply: HttpResponse) {
        assertEquals("sync-api: $claim status", HttpStatusCode.TooManyRequests, reply.status)
        assertEquals("sync-api: $claim body", refusalBody, reply.bodyAsText())
        val wait = reply.headers["Retry-After"]?.toIntOrNull()
        assertTrue("sync-api: $claim Retry-After is ${reply.headers["Retry-After"]}", wait != null && wait in 1..3600)
        assertTrue("sync-api: $claim content type", reply.headers["Content-Type"].orEmpty().startsWith("application/json"))
    }

    @Test
    fun `the caps are twenty per address and two hundred forty together`() {
        assertEquals("sync-api: per address", 20, LOGIN_PER_ADDRESS)
        assertEquals("sync-api: global backstop", 240, LOGIN_GLOBAL)
    }

    @Test
    fun `the twenty first sign-in from one address answers 429 with the fixed body and a bounded wait`() {
        withLogin(playedPeers()) {
            repeat(20) { assertEquals("sync-api: sign-in $it passes", HttpStatusCode.OK, login("a").status) }
            assertRefusedAsLimit("the twenty first sign-in", login("a"))
        }
        assertEquals("sync-api: the refusal counted nothing", 20L, counterOf("a"))
    }

    @Test
    fun `a known name and an unknown name are counted the same`() {
        withLogin(playedPeers()) {
            // Fresh unknown names, so the per-name wrong-password lock never answers first.
            repeat(10) { assertEquals("sync-api: unknown $it", HttpStatusCode.Unauthorized, login("a", name = "ghost$it").status) }
            repeat(10) { assertEquals("sync-api: known $it", HttpStatusCode.OK, login("a").status) }
            assertRefusedAsLimit("a known name after twenty", login("a"))
            assertRefusedAsLimit("an unknown name after twenty", login("a", name = "ghost99"))
        }
    }

    @Test
    fun `a malformed body is counted and the limit answers before the body is read`() {
        withLogin(playedPeers()) {
            repeat(20) {
                val reply = client.post("/v1/auth/login") {
                    contentType(ContentType.Application.Json)
                    setBody("{")
                    header("X-Test-Peer", "a")
                }
                assertEquals("sync-api: malformed $it", HttpStatusCode.BadRequest, reply.status)
            }
            assertRefusedAsLimit("a good body after twenty malformed", login("a"))
        }
    }

    @Test
    fun `one address flooding sign-in does not stop another address from signing in`() {
        withLogin(playedPeers()) {
            repeat(20) { login("a", name = "ghost$it") }
            assertRefusedAsLimit("the flooding address", login("a"))
            assertEquals("sync-api: another address still signs in", HttpStatusCode.OK, login("b").status)
        }
    }

    @Test
    fun `the global backstop refuses many addresses together`() {
        withLogin(playedPeers()) {
            for (index in 1..240) {
                assertTrue("sync-api: peer $index passes", login("p$index", name = "ghost$index").status != HttpStatusCode.TooManyRequests)
            }
            assertRefusedAsLimit("the 241st address", login("p241"))
        }
        assertEquals("sync-api: the global row holds 240", 240L, counterOf(RateLimitCounterStore.GLOBAL_ADDRESS))
    }

    @Test
    fun `the window rolls and the next sign-in passes`() {
        withLogin(playedPeers()) {
            repeat(20) { login("a") }
            clock.nowMs = 59_999
            assertEquals("sync-api: refused one millisecond before the end", HttpStatusCode.TooManyRequests, login("a").status)
            clock.nowMs = 60_000
            assertEquals("sync-api: a new window signs in", HttpStatusCode.OK, login("a").status)
        }
    }

    @Test
    fun `with the rate-limit switch off sign-in is not limited and nothing is counted`() {
        runBlocking { accounts.settings.setRateLimitsEnabled(false) }
        withLogin(playedPeers()) {
            repeat(25) { assertEquals("sync-api: sign-in $it passes", HttpStatusCode.OK, login("a").status) }
        }
        assertEquals("sync-api: no row", -1L, counterOf("a"))
    }

    // Two drivers behind a listed reverse proxy get a bucket each; behind a proxy that is not listed they share one.
    @Test
    fun `behind a listed proxy two forwarded drivers have separate buckets`() {
        val trusted = parseTrustedProxies("10.0.0.0/8")
        val counters = RateLimitCounterStore(temp.db, clock, peerOf = { call ->
            xffKey(call.request.headers["X-Test-Peer"].orEmpty(), call.request.headers.getAll("X-Forwarded-For").orEmpty(), trusted)
        })
        withLogin(counters) {
            repeat(20) { login("10.1.2.3", forwarded = "198.51.100.7") }
            assertRefusedAsLimit("the first driver", login("10.1.2.3", forwarded = "198.51.100.7"))
            assertEquals("sync-api: the second driver signs in", HttpStatusCode.OK, login("10.1.2.3", forwarded = "198.51.100.8").status)
        }
        assertEquals("sync-api: keyed by the driver", 20L, counterOf("198.51.100.7"))
        assertEquals("sync-api: the proxy has no row", -1L, counterOf("10.1.2.3"))
    }

    @Test
    fun `behind a proxy that is not listed the forwarded drivers share the proxy bucket`() {
        val trusted = parseTrustedProxies("192.0.2.1")
        val counters = RateLimitCounterStore(temp.db, clock, peerOf = { call ->
            xffKey(call.request.headers["X-Test-Peer"].orEmpty(), call.request.headers.getAll("X-Forwarded-For").orEmpty(), trusted)
        })
        withLogin(counters) {
            repeat(20) { login("10.1.2.3", forwarded = "198.51.100.7") }
            assertRefusedAsLimit("the second driver shares the bucket", login("10.1.2.3", forwarded = "198.51.100.8"))
        }
        assertEquals("sync-api: keyed by the proxy", 20L, counterOf("10.1.2.3"))
    }

    // One host that cycles addresses inside one IPv6 network is one bucket on login: the network is the key.
    @Test
    fun `one host cycling addresses inside one network is counted as one bucket on login`() {
        withLogin(playedPeers()) {
            for (index in 1..20) {
                assertEquals("sync-api: sign-in from address $index passes", HttpStatusCode.OK, login("2001:db8:0:1::$index").status)
            }
            assertRefusedAsLimit("the twenty first address inside the network", login("2001:db8:0:1::21"))
        }
        assertEquals("sync-api: the network holds the twenty counted", 20L, counterOf("2001:db8:0:1::/64"))
        assertEquals("sync-api: no row for a single address", -1L, counterOf("2001:db8:0:1::1"))
        assertEquals("sync-api: the refusal counted nothing", 20L, counterOf(RateLimitCounterStore.GLOBAL_ADDRESS))
    }

    @Test
    fun `a host in another network still signs in after one network is refused on login`() {
        withLogin(playedPeers()) {
            for (index in 1..20) {
                assertEquals("sync-api: sign-in from address $index passes", HttpStatusCode.OK, login("2001:db8:0:1::$index").status)
            }
            assertRefusedAsLimit("the first network", login("2001:db8:0:1::21"))
            assertEquals("sync-api: another network still signs in", HttpStatusCode.OK, login("2001:db8:0:2::1").status)
        }
    }

    @Test
    fun `the real application module applies the login limit`() {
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
                repeat(20) { login(null) }
                assertRefusedAsLimit("the twenty first sign-in through the module", login(null))
            }
        }
    }
}
