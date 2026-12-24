package dev.breaker.server.syncapi.admin

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.AgentScope
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val PATH = "/v1/admin/transcription-service"
private const val EMPTY_SHAPE = """{"name":"","base_url":"","api_key_set":false,"enabled":false}"""
private const val KEY_TEXT = "made-up-key-value"

/**
 * DELETE /v1/admin/transcription-service, the characters a key may have, and what GET and PUT say about a row
 * that is not in use. The first registered account (alice) is the admin, the second (bob) a plain user.
 */
internal class AdminTranscriptionServiceRemoveTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var tokenStore: TokenStore
    private lateinit var serviceStore: TranscriptionServiceStore
    private val changes = AtomicInteger(0)

    @Before
    fun setUp() {
        temp = openTemp()
        tokenStore = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        serviceStore = TranscriptionServiceStore(temp.db)
    }

    private fun sessionOf(name: String, seed: Int): String {
        val account = TokenFixtures.register(temp, name, seed)
        return "Bearer " + TokenFixtures.issuedOf(runBlocking { tokenStore.issueSession(account.accountId) }).secret.reveal()
    }

    private fun withApp(store: TranscriptionServiceStore = serviceStore, block: suspend ApplicationTestBuilder.() -> Unit) {
        testApplication {
            application { adminTranscriptionServiceRoute(tokenStore, store) { changes.incrementAndGet() } }
            block()
        }
    }

    private suspend fun ApplicationTestBuilder.putBody(auth: String, body: String): HttpResponse =
        client.put(PATH) {
            header("Authorization", auth)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private fun saveOne() = runBlocking { serviceStore.write("svc", "http://a.example:8000", true, KEY_TEXT) }

    private fun saved() = runBlocking { serviceStore.read() }

    // ---------- DELETE ----------

    @Test
    fun `DELETE without a token is 401 and removes nothing`() {
        sessionOf("alice", 1)
        saveOne()
        withApp {
            val response = client.delete(PATH)
            assertEquals("status", HttpStatusCode.Unauthorized, response.status)
            assertEquals("body", UNAUTHORIZED_BODY, response.bodyAsText())
        }
        assertNotNull("the row is there", saved())
        assertEquals("no change is told", 0, changes.get())
    }

    @Test
    fun `DELETE by a plain user or a transcribe agent of the admin is 403 and removes nothing`() {
        val admin = TokenFixtures.register(temp, "alice", 1)
        val agent = TokenFixtures.issuedOf(
            runBlocking { tokenStore.issueAgent(admin.accountId, AgentScope.TRANSCRIBE, "agent-label", null) },
        )
        val bob = sessionOf("bob", 2)
        saveOne()
        withApp {
            for (auth in listOf(bob, "Bearer " + agent.secret.reveal())) {
                val response = client.delete(PATH) { header("Authorization", auth) }
                assertEquals("status", HttpStatusCode.Forbidden, response.status)
                assertEquals("body", FORBIDDEN_BODY, response.bodyAsText())
            }
        }
        assertNotNull("the row is there", saved())
        assertEquals("no change is told", 0, changes.get())
    }

    @Test
    fun `DELETE by the admin removes the row and answers the empty shape, a second time too`() {
        val auth = sessionOf("alice", 1)
        saveOne()
        withApp {
            for (round in 1..2) {
                val response = client.delete(PATH) { header("Authorization", auth) }
                assertEquals("status of round $round", HttpStatusCode.OK, response.status)
                assertEquals("body of round $round", EMPTY_SHAPE, response.bodyAsText())
                assertNull("no row after round $round", saved())
            }
            val get = client.get(PATH) { header("Authorization", auth) }
            assertEquals("GET after DELETE", EMPTY_SHAPE, get.bodyAsText())
        }
        assertEquals("each DELETE is told", 2, changes.get())
    }

    @Test
    fun `DELETE on a closed database is 503`() {
        val auth = sessionOf("alice", 1)
        temp.db.close()
        withApp {
            val response = client.delete(PATH) { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.ServiceUnavailable, response.status)
            assertEquals("body", SERVICE_UNAVAILABLE_BODY, response.bodyAsText())
        }
        assertEquals("no change is told", 0, changes.get())
    }

    // The token check works here and only the setting's own store fails.
    @Test
    fun `DELETE answers 503 when only the setting cannot be removed`() {
        val auth = sessionOf("alice", 1)
        val other = openTemp()
        other.db.close()
        withApp(store = TranscriptionServiceStore(other.db)) {
            val response = client.delete(PATH) { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.ServiceUnavailable, response.status)
            assertEquals("body", SERVICE_UNAVAILABLE_BODY, response.bodyAsText())
        }
        assertEquals("no change is told", 0, changes.get())
    }

    // ---------- PUT: the change is told, the key is dropped and said so ----------

    @Test
    fun `a PUT is told once when it is saved and not when it is refused`() {
        val auth = sessionOf("alice", 1)
        withApp {
            assertEquals("refused", HttpStatusCode.BadRequest, putBody(auth, "{}").status)
            assertEquals("a refused PUT is not told", 0, changes.get())
            val ok = putBody(auth, """{"name":"svc","base_url":"http://a.example:8000","enabled":true}""")
            assertEquals("saved", HttpStatusCode.OK, ok.status)
            assertEquals("a saved PUT is told", 1, changes.get())
        }
    }

    @Test
    fun `a PUT with a new host and no key answers that no key is set`() {
        val auth = sessionOf("alice", 1)
        saveOne()
        withApp {
            val response = putBody(auth, """{"name":"svc","base_url":"http://b.example:8000","enabled":true}""")
            assertEquals(
                "body",
                """{"name":"svc","base_url":"http://b.example:8000","api_key_set":false,"enabled":true}""",
                response.bodyAsText(),
            )
        }
    }

    // ---------- a row without the mark ----------

    @Test
    fun `a row without the mark reads as not in use and without a key until the next PUT`() {
        val auth = sessionOf("alice", 1)
        inTransaction<Int>(temp) { connection ->
            connection.createStatement().use {
                it.executeUpdate(
                    "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) " +
                        "VALUES (1, 'svc', 'http://b.example:8000', '$KEY_TEXT', 1)",
                )
            }
        }
        withApp {
            val before = client.get(PATH) { header("Authorization", auth) }
            assertEquals("status", HttpStatusCode.OK, before.status)
            assertEquals(
                "GET of a row without the mark",
                """{"name":"svc","base_url":"http://b.example:8000","api_key_set":false,"enabled":true,"in_use":false}""",
                before.bodyAsText(),
            )
            val put = putBody(auth, """{"name":"svc","base_url":"http://b.example:8000","enabled":true}""")
            val expected = """{"name":"svc","base_url":"http://b.example:8000","api_key_set":false,"enabled":true}"""
            assertEquals("PUT", expected, put.bodyAsText())
            val after = client.get(PATH) { header("Authorization", auth) }
            assertEquals("GET after the PUT", expected, after.bodyAsText())
        }
    }

    @Test
    fun `the key of B beside A with the mark of A reads as not in use, and a PUT without a key stores none`() {
        val auth = sessionOf("alice", 1)
        saveOne()
        inTransaction<Int>(temp) { connection ->
            connection.createStatement().use { it.executeUpdate("UPDATE transcription_service SET api_key = 'key-of-b' WHERE id = 1") }
        }
        withApp {
            val before = client.get(PATH) { header("Authorization", auth) }
            assertEquals(
                "GET",
                """{"name":"svc","base_url":"http://a.example:8000","api_key_set":false,"enabled":true,"in_use":false}""",
                before.bodyAsText(),
            )
            val put = putBody(auth, """{"name":"svc","base_url":"http://a.example:8000","enabled":true}""")
            assertEquals(
                "PUT",
                """{"name":"svc","base_url":"http://a.example:8000","api_key_set":false,"enabled":true}""",
                put.bodyAsText(),
            )
        }
    }

    // ---------- the characters of a key ----------

    @Test
    fun `a key with a character no header can carry is 400 and changes nothing`() {
        val auth = sessionOf("alice", 1)
        saveOne()
        withApp {
            for (key in listOf("a b", " a", "a\\nb", "a\\r\\nX-Other: 1", "a\\tb", "a\\u007fb", "a\\u00e4b", "a\\u20acb", "a\\u0000b")) {
                val response = putBody(auth, """{"name":"svc","base_url":"http://a.example:8000","enabled":true,"api_key":"$key"}""")
                assertEquals("status for $key", HttpStatusCode.BadRequest, response.status)
                assertEquals(
                    "body for $key",
                    """{"error":"bad_request","message":"transcription service settings are not valid"}""",
                    response.bodyAsText(),
                )
            }
        }
        assertEquals("the key is unchanged", KEY_TEXT, saved()?.apiKey)
        assertEquals("no change is told", 0, changes.get())
    }

    @Test
    fun `a key of the first and the last visible character is saved`() {
        val auth = sessionOf("alice", 1)
        withApp {
            val response = putBody(auth, """{"name":"svc","base_url":"http://a.example:8000","enabled":true,"api_key":"!~"}""")
            assertEquals("status", HttpStatusCode.OK, response.status)
        }
        assertEquals("the key", "!~", saved()?.apiKey)
    }

    // ---------- the key text ----------

    @Test
    fun `the key text is in no answer of GET, PUT and DELETE`() {
        val auth = sessionOf("alice", 1)
        val answers = ArrayList<String>()
        withApp {
            answers.add(
                putBody(auth, """{"name":"svc","base_url":"http://a.example:8000","enabled":true,"api_key":"$KEY_TEXT"}""").bodyAsText(),
            )
            answers.add(client.get(PATH) { header("Authorization", auth) }.bodyAsText())
            answers.add(putBody(auth, """{"name":"svc","base_url":"nonsense","enabled":true,"api_key":"$KEY_TEXT"}""").bodyAsText())
            answers.add(putBody(auth, """{"name":"svc","base_url":"http://b.example:8000","enabled":true}""").bodyAsText())
            answers.add(client.delete(PATH) { header("Authorization", auth) }.bodyAsText())
        }
        assertTrue("control, the first answer says a key is set: ${answers[0]}", answers[0].contains("\"api_key_set\":true"))
        for (answer in answers) {
            assertFalse("the key text is in: $answer", answer.contains(KEY_TEXT))
        }
    }
}
