package dev.breaker.server.whisper.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.breaker.server.whisper.buildTranscriptionApi
import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The poll route's cap is read from the configuration by buildTranscriptionApi: the built api answers 429
 *  on the poll after the configured cap and not before it. The token service is a local fake that answers
 *  every token as a live session token, so only the wiring decides the poll limit. */
internal class PollLimitWiringTest {

    private lateinit var tokenService: HttpServer
    private val opened = ArrayList<AutoCloseable>()

    private fun answerLiveSession(exchange: HttpExchange) {
        val bytes = "{\"account_id\":1,\"kind\":\"session\",\"role\":\"user\"}".toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Before
    fun startTokenService() {
        tokenService = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        tokenService.createContext("/internal/v1/token/use") { exchange -> answerLiveSession(exchange) }
        tokenService.createContext("/internal/v1/token/peek") { exchange -> answerLiveSession(exchange) }
        tokenService.start()
    }

    @After
    fun stopEverything() {
        tokenService.stop(0)
        opened.forEach { it.close() }
    }

    private fun openStore(): JobStore {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return JobFixtures.store(temp, MutableClock(JobFixtures.START))
    }

    private fun config(pollLimitPerMin: Int): WhisperConfig = WhisperConfig(
        bindAddress = "127.0.0.1",
        port = 8080,
        databasePath = "whisper-wiring.db",
        forwarderBaseUrl = "http://whisper-x:9000",
        pollRateLimitPerMin = pollLimitPerMin,
        syncApiBaseUrl = "http://127.0.0.1:${tokenService.address.port}",
        syncApiServiceKey = "svc-key",
    )

    @Test
    fun `the built poll route refuses from the configured cap on and not before it`() {
        val api = buildTranscriptionApi(openStore(), {}, config(2), { 0L })
        testApplication {
            application { api.install(this) }
            val statuses = (1..2).map {
                client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }.status.value
            }
            val refused = client.get("/v1/jobs/999") { header("Authorization", "Bearer tok-s") }
            assertEquals("two polls under the configured cap of two are not refused", listOf(404, 404), statuses)
            assertEquals("the third poll is refused with the configured cap of two", 429, refused.status.value)
            assertEquals("the refusal body is the exact text of the limit", "{\"error\":\"rate limit exceeded\"}", refused.bodyAsText())
        }
    }
}
