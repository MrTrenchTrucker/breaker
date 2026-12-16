package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.accounts.AccountStore
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

/**
 * Tests that every bad PUT body answers 400 with the exact Error body and leaves the stored
 * row unchanged, and that the shapes the contract allows are accepted.
 *
 * The first registered account (alice) is the admin.
 */
internal class AdminTranscriptionServiceBodyTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var tokenStore: TokenStore
    private lateinit var accountStore: AccountStore
    private lateinit var serviceStore: TranscriptionServiceStore

    private val badRequestBody = """{"error":"bad_request","message":"transcription service settings are not valid"}"""
    private val payloadTooLargeBody = """{"error":"payload_too_large","message":"Request body exceeds maximum allowed size"}"""

    @Before
    fun setUp() {
        temp = openTemp()
        tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        accountStore = AccountFixtures.newStore(temp)
        serviceStore = TranscriptionServiceStore(accountStore.db)
    }

    // ---------- helpers ----------

    private fun adminAuth(): String {
        val admin = TokenFixtures.register(temp, "alice", 1)
        val session = TokenFixtures.issuedOf(runBlocking { tokenStore.issueSession(admin.accountId) })
        return "Bearer " + session.secret.reveal()
    }

    /** Runs the block against an application that has only the route under test installed. */
    private fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application { adminTranscriptionServiceRoute(tokenStore, serviceStore) }
            block()
        }
    }

    private suspend fun ApplicationTestBuilder.putBody(auth: String, body: String): HttpResponse =
        client.put("/v1/admin/transcription-service") {
            header("Authorization", auth)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private val goodBody = """{"name":"svc","base_url":"https://example.com","enabled":true}"""

    // ---------- the keep semantics: absent or null api_key keeps the stored key ----------

    @Test
    fun `PUT with api_key absent keeps the stored key`() {
        val auth = adminAuth()
        withApp {
            putBody(auth, """{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":"k1"}""")
            val second = putBody(auth, goodBody)
            assertEquals("second PUT status", HttpStatusCode.OK, second.status)
        }
        val stored = runBlocking { serviceStore.read() }
        assertEquals("the stored key is kept", "k1", stored?.apiKey)
    }

    @Test
    fun `PUT with api_key null keeps the stored key`() {
        val auth = adminAuth()
        withApp {
            putBody(auth, """{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":"k1"}""")
            val second = putBody(auth, """{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":null}""")
            assertEquals("second PUT status", HttpStatusCode.OK, second.status)
        }
        val stored = runBlocking { serviceStore.read() }
        assertEquals("the stored key is kept", "k1", stored?.apiKey)
    }

    // ---------- api_key length and the empty string ----------

    @Test
    fun `PUT with an empty api_key is 400 and leaves the store unchanged`() {
        val auth = adminAuth()
        runBlocking { serviceStore.write("svc", "https://example.com", true, "k1") }
        withApp {
            val response = putBody(auth, """{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":""}""")
            assertEquals("status", HttpStatusCode.BadRequest, response.status)
            assertEquals("body", badRequestBody, response.bodyAsText())
        }
        val stored = runBlocking { serviceStore.read() }
        assertEquals("the key is unchanged", "k1", stored?.apiKey)
    }

    @Test
    fun `PUT with a 512 character api_key is 200 and 513 is 400`() {
        val auth = adminAuth()
        val k512 = "k".repeat(512)
        val k513 = "k".repeat(513)
        withApp {
            val ok = putBody(auth, """{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":"$k512"}""")
            assertEquals("api_key 512 status", HttpStatusCode.OK, ok.status)
            val bad = putBody(auth, """{"name":"svc","base_url":"https://example.com","enabled":true,"api_key":"$k513"}""")
            assertEquals("api_key 513 status", HttpStatusCode.BadRequest, bad.status)
            assertEquals("api_key 513 body", badRequestBody, bad.bodyAsText())
        }
    }

    // ---------- name length and control characters ----------

    @Test
    fun `PUT name boundaries and a control character`() {
        val auth = adminAuth()
        val n64 = "a".repeat(64)
        val n65 = "a".repeat(65)
        withApp {
            val one = putBody(auth, """{"name":"a","base_url":"https://example.com","enabled":true}""")
            assertEquals("name 1 char", HttpStatusCode.OK, one.status)
            val empty = putBody(auth, """{"name":"","base_url":"https://example.com","enabled":true}""")
            assertEquals("name empty", HttpStatusCode.BadRequest, empty.status)
            val ok64 = putBody(auth, """{"name":"$n64","base_url":"https://example.com","enabled":true}""")
            assertEquals("name 64 chars", HttpStatusCode.OK, ok64.status)
            val bad65 = putBody(auth, """{"name":"$n65","base_url":"https://example.com","enabled":true}""")
            assertEquals("name 65 chars", HttpStatusCode.BadRequest, bad65.status)
            val tab = putBody(auth, """{"name":"a\tb","base_url":"https://example.com","enabled":true}""")
            assertEquals("name with a tab", HttpStatusCode.BadRequest, tab.status)
        }
    }

    // ---------- refused base URLs ----------

    @Test
    fun `PUT with each refused base_url is 400 and leaves the store unchanged`() {
        val auth = adminAuth()
        runBlocking { serviceStore.write("svc", "https://example.com", true, "k1") }
        val refused = listOf(
            "ftp://example.com",
            "http://",
            "http://example.com/?k=v",
            "http://user@example.com",
            "example.com",
        )
        withApp {
            for (bad in refused) {
                val response = putBody(auth, """{"name":"svc","base_url":"$bad","enabled":true}""")
                assertEquals("status for $bad", HttpStatusCode.BadRequest, response.status)
                assertEquals("body for $bad", badRequestBody, response.bodyAsText())
            }
        }
        val stored = runBlocking { serviceStore.read() }
        assertEquals("the base_url is unchanged", "https://example.com", stored?.baseUrl)
    }

    // ---------- structural refusals ----------

    @Test
    fun `PUT structural refusals answer 400 with the exact Error body`() {
        val auth = adminAuth()
        val badBodies = listOf(
            """{"name":"svc","base_url":"https://example.com","enabled":"true"}""",
            """{"name":"svc","base_url":"https://example.com"}""",
            """{"name":"svc","base_url":"https://example.com","enabled":true,"x":1}""",
            """{"name":"svc","name":"svc2","base_url":"https://example.com","enabled":true}""",
            """{"name":{"a":1},"base_url":"https://example.com","enabled":true}""",
            "[]",
            "",
        )
        withApp {
            for (body in badBodies) {
                val response = putBody(auth, body)
                assertEquals("status for '$body'", HttpStatusCode.BadRequest, response.status)
                assertEquals("body for '$body'", badRequestBody, response.bodyAsText())
            }
        }
    }

    // ---------- the 4096 byte cap ----------

    @Test
    fun `PUT body of 4096 bytes is not 413 and 4097 bytes is 413`() {
        val auth = adminAuth()
        val prefix = "{\"name\":\"svc\",\"base_url\":\""
        val suffix = "\",\"enabled\":true}"
        val body4096 = prefix + "a".repeat(4096 - prefix.length - suffix.length) + suffix
        assertEquals("the 4096 body has the cap length", 4096, body4096.length)
        val body4097 = prefix + "a".repeat(4097 - prefix.length - suffix.length) + suffix
        assertEquals("the 4097 body is one byte over", 4097, body4097.length)
        withApp {
            val ok = putBody(auth, body4096)
            assertNotEquals("4096 is not 413", HttpStatusCode.PayloadTooLarge, ok.status)
            val bad = putBody(auth, body4097)
            assertEquals("4097 status", HttpStatusCode.PayloadTooLarge, bad.status)
            assertEquals("4097 body", payloadTooLargeBody, bad.bodyAsText())
        }
    }

    @Test
    fun `PUT of 4097 bytes sent chunked with no declared length is 413`() {
        val auth = adminAuth()
        val prefix = "{\"name\":\"svc\",\"base_url\":\""
        val suffix = "\",\"enabled\":true}"
        val body4097 = prefix + "a".repeat(4097 - prefix.length - suffix.length) + suffix
        assertEquals("the 4097 body is one byte over", 4097, body4097.length)
        val bytes = body4097.toByteArray()
        withApp {
            val response = client.put("/v1/admin/transcription-service") {
                header("Authorization", auth)
                contentType(ContentType.Application.Json)
                setBody(object : OutgoingContent.ReadChannelContent() {
                    override fun readFrom(): ByteReadChannel = ByteReadChannel(bytes)
                })
            }
            assertEquals("chunked 4097 status", HttpStatusCode.PayloadTooLarge, response.status)
            assertEquals("chunked 4097 body", payloadTooLargeBody, response.bodyAsText())
        }
    }
}
