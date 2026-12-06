package dev.breaker.server.whisper

import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import dev.breaker.server.whisper.jobs.MutableClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** buildJobStore threads BREAKER_WHISPER_WORKERS into the store's room for processing jobs. */
internal class BuildJobStoreWorkersTest : TempDatabaseTest() {

    private fun config(workers: String?): WhisperConfig {
        val env = mutableMapOf(
            "BREAKER_WHISPER_PORT" to "8080",
            "BREAKER_WHISPER_DB" to "/tmp/test.db",
            "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
            "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
            "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
        )
        if (workers != null) env["BREAKER_WHISPER_WORKERS"] = workers
        return WhisperConfig.fromEnv(env)
    }

    @Test
    fun `two workers let two accounts' jobs be claimed at once`() {
        val store = buildJobStore(openTemp().db, config("2"), MutableClock(JobFixtures.START))
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            store.enqueue(2L, JobFixtures.audio(2))
            assertNotNull("whisper-server: the first claim", store.claimNext())
            assertNotNull("whisper-server: with two workers a second account's job must start", store.claimNext())
        }
    }

    @Test
    fun `the default keeps one job at a time`() {
        val store = buildJobStore(openTemp().db, config(null), MutableClock(JobFixtures.START))
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            store.enqueue(2L, JobFixtures.audio(2))
            assertNotNull("whisper-server: the first claim", store.claimNext())
            assertNull("whisper-server: by default nothing else may start", store.claimNext())
        }
    }
}
