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
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests for [adminTranscriptionServiceRoute]: GET and PUT /v1/admin/transcription-service.
 *
 * Mirrors AdminRegistrationOpenRouteTest. The first registered account (alice) is the admin;
 * the second (bob) is a plain user. The route is installed alone, against the temp database.
 */
internal class AdminTranscriptionServiceRouteTest : TempDatabaseTest() {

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

    /** Runs the block against an application that has only the route under test installed. */
    private fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application { adminTranscriptionServiceRoute(tokenStore, serviceStore) }
            block()
        }
    }

    // ---------- GET refusals ----------

    @Test
    fun `GET without Authorization returns 401`() {
        register("alice", 1)
        withApp {
            val response = client.get("/v1/admin/transcription-service")
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET with a malformed header returns 401`() {
        register("alice", 1)
        withApp {
            val response = client.get("/v1/admin/transcription-service") {
                header("Authorization", "not a bearer header")
            }
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET with a plain user session returns 403`() {
        register("alice", 1)
        val bob = register("bob", 2)
        val auth = bearer(session(bob.accountId))
        withApp {
            val response = client.get("/v1/admin/transcription-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET with an agent token whose scope is not admin returns 403`() {
        val admin = register("alice", 1)
        val auth = bearer(agent(admin.accountId, AgentScope.TRANSCRIBE))
        withApp {
            val response = client.get("/v1/admin/transcription-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    // ---------- GET success ----------

    @Test
    fun `GET with the admin session on an empty table returns 200 and the empty shape`() {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        withApp {
            val response = client.get("/v1/admin/transcription-service") { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, response.status)
            assertEquals(
                "body",
                """{"name":"","base_url":"","api_key_set":false,"enabled":false}""",
                response.bodyAsText(),
            )
        }
    }

    // ---------- PUT with a key: api_key_set and no key text ----------

    @Test
    fun `PUT with a key then GET shows api_key_set true and never the key text`() {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        withApp {
            val put = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":"secret-key-value"}""")
            }
            assertEquals("PUT status", HttpStatusCode.OK, put.status)
            val get = client.get("/v1/admin/transcription-service") { header("Authorization", auth) }
            assertEquals("GET status", HttpStatusCode.OK, get.status)
            val body = get.bodyAsText()
            assertTrue("api_key_set is true", body.contains("\"api_key_set\":true"))
            assertFalse("the key text is not in the answer", body.contains("secret-key-value"))
        }
    }

    // ---------- ordering: 403 before 413, 401 before any body work ----------

    @Test
    fun `PUT by a plain user with a 4097 byte body returns 403 not 413`() {
        register("alice", 1)
        val bob = register("bob", 2)
        val auth = bearer(session(bob.accountId))
        withApp {
            val response = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("x".repeat(4097))
            }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `PUT with an agent token whose scope is not admin returns 403 not 413`() {
        val admin = register("alice", 1)
        val auth = bearer(agent(admin.accountId, AgentScope.TRANSCRIBE))
        withApp {
            val response = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("x".repeat(4097))
            }
            assertEquals("status", HttpStatusCode.Forbidden, response.status)
            assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
        }
    }

    @Test
    fun `GET and PUT with an agent token whose scope is admin return 200`() {
        val admin = register("alice", 1)
        val auth = bearer(agent(admin.accountId, AgentScope.ADMIN))
        withApp {
            val get = client.get("/v1/admin/transcription-service") { header("Authorization", auth) }
            assertEquals("GET status", HttpStatusCode.OK, get.status)
            val put = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"svc","base_url":"https://example.com","enabled":true}""")
            }
            assertEquals("PUT status", HttpStatusCode.OK, put.status)
        }
    }

    @Test
    fun `PUT with no token and bad JSON returns 401`() {
        register("alice", 1)
        withApp {
            val response = client.put("/v1/admin/transcription-service") {
                contentType(ContentType.Application.Json)
                setBody("not json")
            }
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
    }

    // ---------- read-back from the store, not an echo of the request ----------

    @Test
    fun `PUT answers the read-back shape from the store not an echo of the request`() {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        withApp {
            client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":"secret-key-value"}""")
            }
            val response = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("""{"name":"svc2","base_url":"https://example.com","enabled":false}""")
            }
            assertEquals("status", HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue("the read-back reflects the stored key", body.contains("\"api_key_set\":true"))
            assertTrue("the read-back reflects the written name", body.contains("\"name\":\"svc2\""))
        }
    }

    // ---------- closed database: 503 ----------

    @Test
    fun `GET and PUT on a closed database return 503`() {
        val admin = register("alice", 1)
        val auth = bearer(session(admin.accountId))
        temp.db.close()
        withApp {
            val get = client.get("/v1/admin/transcription-service") { header("Authorization", auth) }
            assertEquals("GET status", HttpStatusCode.ServiceUnavailable, get.status)
            assertEquals("GET body", SERVICE_UNAVAILABLE_BODY, get.bodyAsText())
            val put = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
            assertEquals("PUT status", HttpStatusCode.ServiceUnavailable, put.status)
            assertEquals("PUT body", SERVICE_UNAVAILABLE_BODY, put.bodyAsText())
        }
    }
}
