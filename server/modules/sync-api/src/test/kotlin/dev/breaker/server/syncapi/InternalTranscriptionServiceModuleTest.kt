package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SERVICE_KEY = "test-key"
private const val PATH = "/internal/v1/transcription-service"

/** The saved service over the internal module, with the real store on a temp database. */
internal class InternalTranscriptionServiceModuleTest : TempDatabaseTest() {

    private class Reply(val status: HttpStatusCode, val body: String)

    private lateinit var temp: TempDatabase
    private lateinit var store: TranscriptionServiceStore

    @Before
    fun openStore() {
        temp = openTemp()
        store = TranscriptionServiceStore(temp.db)
    }

    private fun ask(key: String = SERVICE_KEY, setup: Application.() -> Unit): Reply {
        var reply: Reply? = null
        runBlocking<Unit> {
            testApplication {
                application(setup)
                val response = client.get(PATH) { header("X-Service-Key", key) }
                reply = Reply(response.status, response.bodyAsText())
            }
        }
        return checkNotNull(reply)
    }

    private fun askInternal(key: String = SERVICE_KEY): Reply =
        ask(key) { internalTranscriptionServiceModule(store, SERVICE_KEY) }

    private fun sql(text: String) {
        inTransaction<Int>(temp) { connection -> connection.createStatement().use { it.executeUpdate(text) } }
    }

    @Test
    fun `nothing saved, saved, switched off and removed are read as they stand`() {
        assertEquals("nothing saved", """{"saved":false}""", askInternal().body)
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        assertEquals(
            "saved",
            """{"saved":true,"base_url":"http://a.example:8000","enabled":true,"api_key":"key-of-a"}""",
            askInternal().body,
        )
        runBlocking { store.write("svc", "http://a.example:8000", false, null) }
        assertEquals(
            "switched off",
            """{"saved":true,"base_url":"http://a.example:8000","enabled":false,"api_key":"key-of-a"}""",
            askInternal().body,
        )
        runBlocking { store.clear() }
        assertEquals("removed", """{"saved":false}""", askInternal().body)
    }

    @Test
    fun `a new server without a key is handed out without the key of the first one`() {
        runBlocking {
            store.write("svc", "http://a.example:8000", true, "key-of-a")
            store.write("svc", "http://b.example:8000", true, null)
        }
        assertEquals(
            """{"saved":true,"base_url":"http://b.example:8000","enabled":true,"api_key":null}""",
            askInternal().body,
        )
    }

    // A release that does not know the mark keeps the key across addresses, so its row can hold the key of A
    // with the address of B. Neither may leave: B would get the key of A.
    @Test
    fun `a row with the key of A and the address of B and no mark hands out neither`() {
        sql(
            "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) " +
                "VALUES (1, 'svc', 'http://b.example:8000', 'key-of-a', 1)",
        )
        val reply = askInternal()
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: body", """{"saved":false}""", reply.body)
    }

    @Test
    fun `a row with the key of A, the address of B and the mark of A hands out neither`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        sql("UPDATE transcription_service SET base_url = 'http://b.example:8000' WHERE id = 1")
        val reply = askInternal()
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: body", """{"saved":false}""", reply.body)
    }

    // The write of a release that does not know the mark: the row alone, and the stored key kept when none is given.
    private fun writeWithoutMark(baseUrl: String, apiKey: String?) {
        val key = if (apiKey == null) "NULL" else "'$apiKey'"
        sql(
            "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) VALUES (1, 'svc', '$baseUrl', $key, 1) " +
                "ON CONFLICT(id) DO UPDATE SET name = excluded.name, base_url = excluded.base_url, enabled = excluded.enabled, " +
                "api_key = COALESCE(excluded.api_key, transcription_service.api_key)",
        )
    }

    // Saved here with A, then on such a release B with its own key and A with an empty key field, then this release again.
    // whisper-server sends audio and key only to what this route hands out, so A must not come with the key of B.
    @Test
    fun `the round trip over a release without the mark never hands out the key of B for A`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        writeWithoutMark("http://b.example:8000", "key-of-b")
        assertEquals("sync-api: B, saved without the mark", """{"saved":false}""", askInternal().body)
        writeWithoutMark("http://a.example:8000", null)
        val row = inTransaction<List<String>>(temp) { connection ->
            TestDatabases.strings(connection, "SELECT base_url || ' ' || api_key FROM transcription_service")
        }
        assertEquals("sync-api: control, the key of B stands beside A", listOf("http://a.example:8000 key-of-b"), row)
        val reply = askInternal()
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: neither address nor key", """{"saved":false}""", reply.body)

        runBlocking { store.write("svc", "http://a.example:8000", true, null) }
        assertEquals(
            "sync-api: saved here again without a key",
            """{"saved":true,"base_url":"http://a.example:8000","enabled":true,"api_key":null}""",
            askInternal().body,
        )
    }

    @Test
    fun `a closed database is 503 for the right key and 403 for a wrong one`() {
        temp.db.close()
        val right = askInternal()
        assertEquals("sync-api: right key status", HttpStatusCode.ServiceUnavailable, right.status)
        assertEquals("sync-api: right key body", """{"error":"unavailable"}""", right.body)
        val wrong = askInternal(key = "wrong-key")
        assertEquals("sync-api: wrong key status", HttpStatusCode.Forbidden, wrong.status)
        assertEquals("sync-api: wrong key body", """{"error":"bad_service_key"}""", wrong.body)
    }

    @Test
    fun `the path is 404 on the public module with the right key and a saved row`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        val tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        val onPublic = ask {
            syncApiModule(
                AccountFixtures.newStore(temp),
                tokens,
                SyncRouteTestSupport.newStore(temp),
                HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
            )
        }
        assertEquals("sync-api: the public module", HttpStatusCode.NotFound, onPublic.status)
        assertEquals("sync-api: control, the internal module", HttpStatusCode.OK, askInternal().status)
    }

    // A source pin: main() needs a socket. Gradle runs tests with the module folder as the working directory.
    @Test
    fun `main mounts the read route once, on the internal listener`() {
        val file = File("src/main/kotlin/dev/breaker/server/syncapi/SyncApiMain.kt")
        assertTrue("the source file must exist: ${file.absolutePath}", file.isFile)
        val text = file.readText()
        val call = "internalTranscriptionServiceModule(TranscriptionServiceStore(db), serviceKey)"
        assertEquals("calls with the real store and key", 1, Regex(Regex.escape(call)).findAll(text).count())
        assertEquals("calls at all", 1, Regex("internalTranscriptionServiceModule\\(").findAll(text).count())
        val internalListener = text.substringAfter("val internalServer = ").substringBefore("internalServer.start(")
        assertTrue("the call stands in the internal listener", internalListener.contains(call))
    }
}
