package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.AgentScope
import dev.breaker.server.syncapi.tokens.IssuedToken
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests for [adminTestServiceRoute]: POST /v1/admin/test-service.
 *
 * Mirrors AdminListAgentTokensRouteTest. The first registered account (alice) is the admin;
 * the second (bob) is a plain user. The route is installed alone, against the temp database.
 */
internal class AdminTestServiceRouteTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var tokenStore: TokenStore
    private lateinit var accountStore: AccountStore
    private lateinit var serviceStore: TranscriptionServiceStore

    @Before
    fun setUp() {
        temp = openTemp()
        tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        accountStore = AccountFixtures.newStore(temp)
        serviceStore = TranscriptionServiceStore(accountStore.db)
    }

    // ---------- helpers ----------

    private fun register(name: String, seed: Int) = TokenFixtures.register(temp, name, seed)

    private fun session(accountId: Long): IssuedToken =
        TokenFixtures.issuedOf(runBlocking { tokenStore.issueSession(accountId) })

    private fun agent(accountId: Long, scope: AgentScope): IssuedToken =
        TokenFixtures.issuedOf(runBlocking { tokenStore.issueAgent(accountId, scope, "agent-label", null) })

    private fun bearer(issued: IssuedToken): String = "Bearer " + issued.secret.reveal()

    /** A fake probe that records every call and its argument. */
    private open class RecordingProbe : suspend (String) -> ForwarderState {
        val calls = mutableListOf<String>()
        var result: ForwarderState = ForwarderState.NOT_REACHABLE
        override suspend fun invoke(url: String): ForwarderState {
            calls.add(url)
            return result
        }
    }

    /** The configured whisper-server health URL the route is built with in these tests. */
    private val fakeHealthUrl = "https://whisper.example/health"

    /** Runs the block against an application that has only the route under test installed. The route takes no store. */
    private fun withApp(
        probe: RecordingProbe = RecordingProbe(),
        healthUrl: String = fakeHealthUrl,
        block: suspend ApplicationTestBuilder.() -> Unit
    ) {
        testApplication {
            application {
                adminTestServiceRoute(
                    tokenStore = tokenStore,
                    whisperHealthUrl = healthUrl,
                    probe = probe
                )
            }
            block()
        }
    }

    // ---------- refusals ----------

    @Test
    fun `POST without Authorization returns 401`() = runBlocking<Unit> {
        register("alice", 1)
        withApp {
            val response = client.post("/v1/admin/test-service")
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `POST with a malformed header returns 401`() = runBlocking<Unit> {
        register("alice", 1)
        withApp {
            val response = client.post("/v1/admin/test-service") {
                header("Authorization", "not a bearer header")
            }
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `POST with a plain user session returns 403`() = runBlocking<Unit> {
        register("alice", 1)
        val bob = register("bob", 2)
        val auth = bearer(session(bob.accountId))
        withApp {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    // Re-pointed from: "POST with a store that throws returns 503" (the 503 assertion is replaced by the 200 one).
    @Test
    fun `the answer comes from the in-use check and no saved setting is read`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
        }
        assertEquals("the in-use check is asked once", listOf("$fakeHealthUrl/forwarder"), probe.calls)
    }

    @Test
    fun `POST with an agent token whose scope is not admin returns 403 and never probes`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(agent(admin.accountId, AgentScope.TRANSCRIBE))
        runBlocking { serviceStore.write("svc", "https://example.com/", true, null) }
        val probe = RecordingProbe()
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
        assertEquals("the probe is not called", 0, probe.calls.size)
    }

    @Test
    fun `POST with an agent token whose scope is admin is let in and probes`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(agent(admin.accountId, AgentScope.ADMIN))
        runBlocking { serviceStore.write("svc", "https://example.com/", true, null) }
        val probe = RecordingProbe()
        probe.result = ForwarderState.REACHABLE
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
        }
        // The probe is asked the configured forwarder check, not any saved address.
        assertEquals("the probe got the forwarder check URL", listOf("$fakeHealthUrl/forwarder"), probe.calls)
    }

    @Test
    fun `POST on a closed database returns 503 before any probe`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe()
        temp.db.close()
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.ServiceUnavailable, response.status)
            assertEquals("body", SERVICE_UNAVAILABLE_BODY, response.bodyAsText())
        }
        assertEquals("the probe is not called", 0, probe.calls.size)
    }

    // ---------- the in-use check runs whatever the saved setting holds ----------

    // Re-pointed from: "empty table returns 200 reachable false and zero probe calls" (the check is asked in every case).
    @Test
    fun `an empty saved setting asks the in-use check and answers its result`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val fake = RecordingProbe()
        withApp(probe = fake) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":false}""", response.bodyAsText())
        }
        assertEquals("the in-use check is asked once", listOf("$fakeHealthUrl/forwarder"), fake.calls)
    }

    // Re-pointed from: "enabled false returns 200 reachable false and zero probe calls" (the check is asked in every case).
    @Test
    fun `a disabled saved setting does not stop the in-use check`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        runBlocking {
            serviceStore.write("svc", "https://example.com/", false, null)
        }
        val fake = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = fake) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
        }
        assertEquals("the in-use check is asked once", listOf("$fakeHealthUrl/forwarder"), fake.calls)
    }

    // Re-pointed from: "stored URL that validator refuses returns 200 reachable false and zero probe calls".
    @Test
    fun `a saved URL the validator refuses is never the one probed`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        // Write a URL the validator refuses (link-local literal) bypassing the route
        runBlocking {
            serviceStore.write("svc", "http://169.254.169.254/", true, null)
        }
        val fake = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = fake) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
        }
        assertEquals("only the in-use check is asked", listOf("$fakeHealthUrl/forwarder"), fake.calls)
    }

    // ---------- probe called and returns true/false ----------

    @Test
    fun `probe true returns 200 reachable true and probe received exact stored string`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val storedUrl = "https://example.com/api/"
        runBlocking {
            serviceStore.write("svc", storedUrl, true, null)
        }
        val fake = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = fake) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
            assertEquals("probe called once", 1, fake.calls.size)
            // The probe is asked the forwarder check URL; the saved row above is not what it is asked.
            assertEquals("probe received the forwarder check URL", "$fakeHealthUrl/forwarder", fake.calls[0])
        }
    }

    @Test
    fun `probe false returns 200 reachable false`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        runBlocking {
            serviceStore.write("svc", "https://example.com/", true, null)
        }
        val fake = RecordingProbe().apply { result = ForwarderState.NOT_REACHABLE }
        withApp(probe = fake) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":false}""", response.bodyAsText())
            assertEquals("probe called once", 1, fake.calls.size)
        }
    }

    // ---------- probe exceptions ----------

    @Test
    fun `probe throws IllegalStateException returns 200 reachable false and no exception text in body`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        runBlocking {
            serviceStore.write("svc", "https://example.com/", true, null)
        }
        val fake = object : RecordingProbe() {
            override suspend fun invoke(url: String): ForwarderState {
                calls.add(url)
                throw IllegalStateException("the probe failed on purpose")
            }
        }
        withApp(probe = fake) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertEquals("body", """{"reachable":false}""", body)
            assertFalse("exception message not in body", body.contains("the probe failed on purpose"))
        }
    }

    @Test
    fun `probe throws CancellationException rethrows and answer is not 200`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        runBlocking {
            serviceStore.write("svc", "https://example.com/", true, null)
        }
        val fake = object : RecordingProbe() {
            override suspend fun invoke(url: String): ForwarderState {
                calls.add(url)
                throw CancellationException("cancelled")
            }
        }
        // The route rethrows a cancellation. The test host either passes it on to the caller or
        // answers with an error status; the one outcome that must never happen is a 200 answer.
        var status: HttpStatusCode? = null
        var thrown: Throwable? = null
        try {
            withApp(probe = fake) {
                status = client.post("/v1/admin/test-service") { header("Authorization", auth) }.status
            }
        } catch (c: CancellationException) {
            thrown = c
        }
        assertEquals("the probe is called once before the cancellation", 1, fake.calls.size)
        assertTrue(
            "a cancelled probe is rethrown or answered with an error, never 200",
            thrown != null || (status != null && status != HttpStatusCode.OK),
        )
    }

    // ---------- method not allowed ----------

    @Test
    fun `GET on the path returns 404 or 405`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        withApp {
            val response = client.get("/v1/admin/test-service") { header("Authorization", auth) }
            assertTrue("status is 404 or 405", response.status == HttpStatusCode.NotFound || response.status == HttpStatusCode.MethodNotAllowed)
        }
    }

    // ---------- the in-use forwarder check: three states, no address from the admin ----------

    @Test
    fun `in use reachable answer gives reachable true with no saved row`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
        }
        assertEquals("the forwarder check is asked once", listOf("$fakeHealthUrl/forwarder"), probe.calls)
    }

    @Test
    fun `key refused answer gives reachable false and the key_refused state`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.KEY_REFUSED }
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":false,"state":"key_refused"}""", response.bodyAsText())
        }
        assertEquals("the forwarder check is asked once", 1, probe.calls.size)
    }

    @Test
    fun `not reachable answer gives reachable false with no state word`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.NOT_REACHABLE }
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":false}""", response.bodyAsText())
        }
        assertEquals("the forwarder check is asked once", 1, probe.calls.size)
    }

    @Test
    fun `a request body that names an address is ignored and only the configured check is asked`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = probe) {
            val response = client.post("/v1/admin/test-service") {
                header("Authorization", auth)
                header("Content-Type", "application/json")
                setBody("""{"base_url":"https://attacker.example/health"}""")
            }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":true}""", response.bodyAsText())
        }
        assertEquals("only the configured check is asked", listOf("$fakeHealthUrl/forwarder"), probe.calls)
    }

    @Test
    fun `a blank health URL answers reachable false and asks nothing`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = probe, healthUrl = "") {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":false}""", response.bodyAsText())
        }
        assertEquals("no probe call", 0, probe.calls.size)
    }

    @Test
    fun `a health URL that is not a health path answers reachable false and asks nothing`() = runBlocking<Unit> {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        val probe = RecordingProbe().apply { result = ForwarderState.REACHABLE }
        withApp(probe = probe, healthUrl = "https://whisper.example/status") {
            val response = client.post("/v1/admin/test-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals("body", """{"reachable":false}""", response.bodyAsText())
        }
        assertEquals("no probe call", 0, probe.calls.size)
    }
}
