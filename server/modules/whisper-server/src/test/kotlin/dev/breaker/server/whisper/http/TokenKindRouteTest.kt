package dev.breaker.server.whisper.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The real HttpTokenCheck against a fake sync-api that answers one body on both token-check paths. A body without an
// exact kind is refused before the upload is read on enqueue and before the job lookup on poll: 503, error-only.
// The controls answer with the session and the agent kinds as before.
internal class TokenKindRouteTest {

    private val opened = ArrayList<TempDatabase>()
    private val servers = ArrayList<HttpServer>()

    private fun openStore(): JobStore {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    @After
    fun tearDown() {
        for (server in servers) {
            server.stop(0)
        }
        for (temp in opened) {
            temp.close()
        }
    }

    /** A fake sync-api that answers [body] with 200 on both token-check paths. */
    private fun syncApi(body: String): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val handler = object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.createContext("/internal/v1/token/use", handler)
        server.createContext("/internal/v1/token/peek", handler)
        server.start()
        servers.add(server)
        return server
    }

    private fun tokenCheckFor(server: HttpServer): HttpTokenCheck =
        HttpTokenCheck("http://127.0.0.1:${server.address.port}", "test-key")

    private fun refusedBodies(): List<Pair<String, String>> = listOf(
        "missing kind" to "{\"account_id\":7,\"role\":\"user\"}",
        "empty kind" to "{\"account_id\":7,\"kind\":\"\",\"role\":\"user\"}",
        "kind in another case" to "{\"account_id\":7,\"kind\":\"Agent\",\"role\":\"user\"}",
        "kind that is another word" to "{\"account_id\":7,\"kind\":\"service\",\"role\":\"user\"}",
        "kind only inside another member" to "{\"account_id\":7,\"role\":\"user\",\"meta\":{\"kind\":\"agent\"}}",
    )

    @Test(timeout = 60_000)
    fun `a token answer without an exact kind is 503 on enqueue and the upload is not read`() {
        for ((label, body) in refusedBodies()) {
            val api = syncApi(body)
            val store = openStore()
            val uploadReads = AtomicInteger(0)
            withTranscriptionApi(
                store,
                readMultipart = {
                    uploadReads.incrementAndGet()
                    error("the upload must not be read when the kind is refused")
                },
                tokenCheck = tokenCheckFor(api),
            ) { client ->
                val response = client.post("/v1/audio/transcriptions") {
                    header("Authorization", "Bearer tok-abc")
                    setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
                }
                assertEquals("$label: enqueue answers 503", 503, response.status.value)
                assertEquals("$label: the body is the plain unavailable answer", "{\"error\":\"unavailable\"}", response.bodyAsText())
                assertEquals("$label: the upload was not read", 0, uploadReads.get())
                assertTrue("$label: nothing is enqueued", store.get(1) == null)
            }
        }
    }

    @Test(timeout = 60_000)
    fun `a token answer without an exact kind is 503 on poll and not a job answer`() {
        for ((label, body) in refusedBodies()) {
            val api = syncApi(body)
            val store = openStore()
            withTranscriptionApi(store, tokenCheck = tokenCheckFor(api)) { client ->
                store.enqueue(1L, JobFixtures.audio(1))
                val response = client.get("/v1/jobs/1") {
                    header("Authorization", "Bearer tok-abc")
                }
                assertEquals("$label: poll answers 503, not the queued job", 503, response.status.value)
                assertEquals("$label: the body is the plain unavailable answer", "{\"error\":\"unavailable\"}", response.bodyAsText())
            }
        }
    }

    @Test(timeout = 60_000)
    fun `kind session and kind agent still enqueue and poll`() {
        for (kind in listOf("session", "agent")) {
            val api = syncApi("{\"account_id\":1,\"kind\":\"$kind\",\"role\":\"user\"}")
            val store = openStore()
            withTranscriptionApi(store, tokenCheck = tokenCheckFor(api)) { client ->
                val posted = client.post("/v1/audio/transcriptions") {
                    header("Authorization", "Bearer tok-abc")
                    setBody(multipartBody(file = JobFixtures.audio(1), model = "m"))
                }
                assertEquals("kind $kind: enqueue answers 202", 202, posted.status.value)
                val polled = client.get("/v1/jobs/1") {
                    header("Authorization", "Bearer tok-abc")
                }
                assertEquals("kind $kind: poll answers 200", 200, polled.status.value)
                assertEquals(
                    "kind $kind: the queued job is shown",
                    "{\"status\":\"queued\",\"result\":null,\"queue_position\":1}",
                    polled.bodyAsText(),
                )
            }
        }
    }
}
