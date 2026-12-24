package dev.breaker.server.syncapi.servicecheck

import dev.breaker.server.syncapi.settings.StoredTranscriptionService
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PATH = "/internal/v1/transcription-service"

/** GET /internal/v1/transcription-service with an injected reader: the four answers, and the key check in front. */
internal class TranscriptionServiceReadRouteTest {

    private class Reply(val status: HttpStatusCode, val body: String)

    private val reads = AtomicInteger(0)

    private fun ask(key: String?, read: suspend () -> StoredTranscriptionService?): Reply {
        var reply: Reply? = null
        runBlocking<Unit> {
            testApplication {
                application {
                    routing {
                        transcriptionServiceReadRoute("test-key") {
                            reads.incrementAndGet()
                            read()
                        }
                    }
                }
                val response = client.get(PATH) { if (key != null) header("X-Service-Key", key) }
                reply = Reply(response.status, response.bodyAsText())
            }
        }
        return checkNotNull(reply)
    }

    private fun row(
        baseUrl: String = "http://a.example:8000",
        enabled: Boolean = true,
        apiKey: String? = null,
        inUse: Boolean = true,
    ) = StoredTranscriptionService(name = "svc", baseUrl = baseUrl, enabled = enabled, apiKey = apiKey, inUse = inUse)

    @Test
    fun `a wrong, a missing and a blank key are 403 and nothing is read`() {
        for (key in listOf("wrong-key", "test-key-extra", "test", "", " ", null)) {
            val reply = ask(key) { row(apiKey = "made-up") }
            assertEquals("sync-api: status for $key", HttpStatusCode.Forbidden, reply.status)
            assertEquals("sync-api: body for $key", """{"error":"bad_service_key"}""", reply.body)
        }
        assertEquals("sync-api: reads", 0, reads.get())
    }

    @Test
    fun `no row answers saved false and nothing else`() {
        val reply = ask("test-key") { null }
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: body", """{"saved":false}""", reply.body)
        assertEquals("sync-api: reads", 1, reads.get())
    }

    @Test
    fun `a row that is not in use answers saved false, without its address and key`() {
        val reply = ask("test-key") { row(apiKey = "made-up", inUse = false) }
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals("sync-api: body", """{"saved":false}""", reply.body)
    }

    @Test
    fun `a row with a key answers address, switch and key`() {
        val reply = ask("test-key") { row(apiKey = "made-up") }
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals(
            "sync-api: body",
            """{"saved":true,"base_url":"http://a.example:8000","enabled":true,"api_key":"made-up"}""",
            reply.body,
        )
    }

    @Test
    fun `a switched off row without a key is saved, not enabled, and has a null key`() {
        val reply = ask("test-key") { row(enabled = false) }
        assertEquals("sync-api: status", HttpStatusCode.OK, reply.status)
        assertEquals(
            "sync-api: body",
            """{"saved":true,"base_url":"http://a.example:8000","enabled":false,"api_key":null}""",
            reply.body,
        )
    }

    @Test
    fun `quotes, backslashes and letters outside ASCII are escaped or passed on in address and key`() {
        val reply = ask("test-key") { row(baseUrl = "http://a/\"\\\u00e4", apiKey = "k\"\\\n\u00e4\u20ac") }
        assertEquals(
            "sync-api: body",
            "{\"saved\":true,\"base_url\":\"http://a/\\\"\\\\\u00e4\",\"enabled\":true,\"api_key\":\"k\\\"\\\\\\n\u00e4\u20ac\"}",
            reply.body,
        )
    }

    @Test
    fun `a failing read is 503 and never saved false, and its text stays inside`() {
        val reply = ask("test-key") { throw IllegalStateException("the database is closed") }
        assertEquals("sync-api: status", HttpStatusCode.ServiceUnavailable, reply.status)
        assertEquals("sync-api: body", """{"error":"unavailable"}""", reply.body)
    }

    // The answering function is mounted on a route of the test, so the test sees what leaves it.
    @Test(timeout = 20_000)
    fun `a cancelled read is passed on and not answered`() {
        val sawCancellation = AtomicBoolean(false)
        var body: String? = null
        runBlocking<Unit> {
            testApplication {
                application {
                    routing {
                        get("/t") {
                            try {
                                answerSavedService(call) { throw CancellationException("x") }
                            } catch (_: CancellationException) {
                                sawCancellation.set(true)
                                call.respondText("cancelled")
                            }
                        }
                    }
                }
                body = client.get("/t").bodyAsText()
            }
        }
        assertTrue("sync-api: the cancellation is seen", sawCancellation.get())
        assertEquals("sync-api: the route itself wrote nothing", "cancelled", body)
    }
}
