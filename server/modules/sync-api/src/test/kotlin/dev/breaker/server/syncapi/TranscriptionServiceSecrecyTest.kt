package dev.breaker.server.syncapi

import dev.breaker.server.syncapi.accounts.AccountFixtures
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.handoff.HandoffFixtures
import dev.breaker.server.syncapi.settings.TranscriptionServiceStore
import dev.breaker.server.syncapi.tokens.TokenFixtures
import dev.breaker.server.syncapi.tokens.TokenStore
import dev.breaker.server.syncapi.transcriptions.SyncRouteTestSupport
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SERVICE_KEY = "test-key"
private const val KEY_TEXT = "made-up-key-value"
private const val ADMIN_PATH = "/v1/admin/transcription-service"
private const val INTERNAL_PATH = "/internal/v1/transcription-service"

/**
 * The API key leaves sync-api in one answer only, the internal read of a row that is in use. The number of the mark leaves
 * it in none: with it a guessed key could be tried out. Neither is printed.
 */
internal class TranscriptionServiceSecrecyTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var tokens: TokenStore
    private lateinit var store: TranscriptionServiceStore
    private lateinit var auth: String

    @Before
    fun setUp() {
        temp = openTemp()
        tokens = TokenFixtures.tokenStore(temp, AccountFixtures.fixedClock)
        store = TranscriptionServiceStore(temp.db)
        val admin = TokenFixtures.register(temp, "alice", 1)
        auth = "Bearer " + TokenFixtures.issuedOf(runBlocking { tokens.issueSession(admin.accountId) }).secret.reveal()
    }

    private fun storedNumber(): String = inTransaction<Long>(temp) { connection ->
        TestDatabases.longs(connection, "SELECT int_value FROM server_settings WHERE setting_key = 'transcription_service_in_use'").single()
    }.toString()

    private fun sql(text: String) {
        inTransaction<Int>(temp) { connection -> connection.createStatement().use { it.executeUpdate(text) } }
    }

    /** What the public module answers to every request that has to do with the service, one text per answer. */
    private fun publicAnswers(put: String? = null): List<String> {
        val answers = ArrayList<String>()
        testApplication {
            application {
                syncApiModule(
                    AccountFixtures.newStore(temp),
                    tokens,
                    SyncRouteTestSupport.newStore(temp),
                    HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                    whisperHealthUrl = "http://127.0.0.1:9/health",
                )
            }
            if (put != null) {
                val response = client.put(ADMIN_PATH) {
                    header("Authorization", auth)
                    contentType(ContentType.Application.Json)
                    setBody(put)
                }
                answers.add(response.bodyAsText())
            }
            answers.add(client.get(ADMIN_PATH) { header("Authorization", auth) }.bodyAsText())
            answers.add(client.post("/v1/admin/test-service") { header("Authorization", auth) }.bodyAsText())
            answers.add(client.get("/v1/status") { header("Authorization", auth) }.bodyAsText())
        }
        return answers
    }

    private fun deleteAnswer(): String {
        var body: String? = null
        testApplication {
            application {
                syncApiModule(
                    AccountFixtures.newStore(temp),
                    tokens,
                    SyncRouteTestSupport.newStore(temp),
                    HandoffFixtures.handoffStore(temp, tokens, AccountFixtures.fixedClock),
                )
            }
            body = client.delete(ADMIN_PATH) { header("Authorization", auth) }.bodyAsText()
        }
        return checkNotNull(body)
    }

    private fun internalAnswer(): String {
        var body: String? = null
        testApplication {
            application { internalTranscriptionServiceModule(store, SERVICE_KEY) }
            body = client.get(INTERNAL_PATH) { header("X-Service-Key", SERVICE_KEY) }.bodyAsText()
        }
        return checkNotNull(body)
    }

    /** Runs [block] with both standard streams replaced and returns the text written to them. */
    private fun printedBy(block: () -> Unit): String {
        val out = ByteArrayOutputStream()
        val realOut = System.out
        val realErr = System.err
        val capture = PrintStream(out, true, "UTF-8")
        System.setOut(capture)
        System.setErr(capture)
        try {
            block()
        } finally {
            System.setOut(realOut)
            System.setErr(realErr)
        }
        return out.toString("UTF-8")
    }

    @Test
    fun `the key and the number are in no public answer, no row text and no printed line`() {
        val numbers = LinkedHashSet<String>()
        val shown = ArrayList<String>()
        val internal = ArrayList<String>()
        val printed = printedBy {
            val body = """{"name":"svc","base_url":"http://a.example:8000","enabled":true,"api_key":"$KEY_TEXT"}"""
            shown.addAll(publicAnswers(put = body))
            numbers.add(storedNumber())
            shown.add(runBlocking { store.read() }.toString())
            internal.add(internalAnswer())

            // The same row with another address: it is not in use.
            sql("UPDATE transcription_service SET base_url = 'http://b.example:8000' WHERE id = 1")
            shown.addAll(publicAnswers())
            shown.add(runBlocking { store.read() }.toString())
            shown.add(internalAnswer())

            shown.addAll(publicAnswers(put = """{"name":"svc","base_url":"http://b.example:8000","enabled":true}"""))
            numbers.add(storedNumber())
            internal.add(internalAnswer())
            shown.add(deleteAnswer())
            temp.db.close()
            shown.addAll(publicAnswers(put = body))
            shown.add(internalAnswer())
        }
        assertEquals("control, the number computed outside this code", "7388093041490566789", numbers.first())
        assertEquals("control, two numbers", 2, numbers.size)
        assertTrue("control, the internal answer of a row in use holds its key: $internal", internal.first().contains(KEY_TEXT))
        for (text in shown + printed) {
            assertFalse("the key is in: $text", text.contains(KEY_TEXT))
        }
        for (number in numbers) {
            for (text in shown + internal + printed) {
                assertFalse("the number is in: $text", text.contains(number))
            }
        }
    }
}
