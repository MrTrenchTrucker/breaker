package dev.breaker.server.whisper.http

import dev.breaker.server.whisper.buildTranscriptionApi
import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.JobStore
import dev.breaker.server.whisper.jobs.MutableClock
import dev.breaker.server.whisper.worker.DownstreamConfig
import dev.breaker.server.whisper.worker.ForwarderHealthCheck
import dev.breaker.server.whisper.worker.ForwarderHealthState
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The GET /health/forwarder route: one word per state, 404 when no check is wired, and no address or key in the body. */
internal class ForwarderHealthRouteTest {

    private fun jobStore(temp: TempDatabase): JobStore = JobFixtures.store(temp, MutableClock(JobFixtures.START))

    /** Installs the transcription routes with the given check and returns the status and body of one GET. */
    private fun getForwarder(check: (suspend () -> ForwarderHealthState)?): Pair<HttpStatusCode, String> {
        val temp = TestDatabases.openTemp()
        try {
            var result: Pair<HttpStatusCode, String>? = null
            testApplication {
                application { TranscriptionApi(jobStore(temp), {}, forwarderHealth = check).install(this) }
                val response = client.get("/health/forwarder")
                result = Pair(response.status, response.bodyAsText())
            }
            return result!!
        } finally {
            temp.close()
        }
    }

    @Test
    fun `GET health forwarder answers 200 with the reachable state and needs no auth header`() {
        val (status, body) = getForwarder({ ForwarderHealthState.REACHABLE })
        assertEquals(HttpStatusCode.OK, status)
        assertEquals("""{"forwarder":"reachable"}""", body)
    }

    @Test
    fun `GET health forwarder answers 200 with the key refused state`() {
        val (status, body) = getForwarder({ ForwarderHealthState.KEY_REFUSED })
        assertEquals(HttpStatusCode.OK, status)
        assertEquals("""{"forwarder":"key_refused"}""", body)
    }

    @Test
    fun `GET health forwarder answers 200 with the not reachable state`() {
        val (status, body) = getForwarder({ ForwarderHealthState.NOT_REACHABLE })
        assertEquals(HttpStatusCode.OK, status)
        assertEquals("""{"forwarder":"not_reachable"}""", body)
    }

    @Test
    fun `GET health forwarder answers 404 when no check is wired`() {
        val (status, _) = getForwarder(null)
        assertEquals(HttpStatusCode.NotFound, status)
    }

    @Test
    fun `the forwarder answer never holds the forwarder address or its key`() {
        val temp = TestDatabases.openTemp()
        try {
            val config = WhisperConfig(
                bindAddress = "bind.example",
                port = 8080,
                databasePath = "unused.db",
                forwarderBaseUrl = "http://user:SECRET@forwarder.example:61637/v1/tok?api_key=KEY123",
                syncApiBaseUrl = "https://sync.example",
                syncApiServiceKey = "svc-key",
            )
            val check = ForwarderHealthCheck(DownstreamConfig(baseUrl = config.forwarderBaseUrl, apiKey = "KEY123"))
            val api = buildTranscriptionApi(jobStore(temp), {}, config, { 0L }, forwarderHealth = { check.check() })
            var body = ""
            testApplication {
                application { api.install(this) }
                body = client.get("/health/forwarder").bodyAsText()
            }
            for (secret in listOf("SECRET", "KEY123", "user", "@", "forwarder.example", "61637", "api_key", "/v1/tok")) {
                assertFalse("forwarder answer leaked '$secret': $body", body.contains(secret))
            }
        } finally {
            temp.close()
        }
    }
}
