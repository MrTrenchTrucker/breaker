package dev.breaker.server.whisper

import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.MutableClock
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Test

/** The api built from the configuration takes the erase call with the service key of the stack. */
internal class AccountEraseWiringTest : TempDatabaseTest() {

    @Test
    fun `the built server erases with the sync-api service key and refuses another`() {
        val config = WhisperConfig(
            bindAddress = "127.0.0.1",
            port = 8080,
            databasePath = "/tmp/whisper-wiring.db",
            forwarderBaseUrl = "http://whisper-x:9000",
            syncApiBaseUrl = "http://127.0.0.1:9",
            syncApiServiceKey = "key-of-the-stack",
        )
        val store = JobFixtures.store(openTemp(), MutableClock(JobFixtures.START))
        val api = buildTranscriptionApi(store, {}, config, { 0L })
        testApplication {
            application { api.install(this) }
            val statuses = listOf("key-of-the-stack", "another-key").map { key ->
                client.post("/internal/v1/account-erase") {
                    header("X-Service-Key", key)
                    setBody("{\"account_id\":1,\"gone\":true}")
                }.status.value
            }
            assertEquals(listOf(200, 401), statuses)
        }
    }
}
