package dev.breaker.server.whisper.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * BREAKER_WHISPER_MAX_BODY_BYTES (total request body, default 26 MiB, 1..64 MiB),
 * BREAKER_WHISPER_MAX_QUEUED_JOBS (default 200, 1..100000) and
 * BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT (default 20, 1..100000): optional; a present value
 * must be a whole number in its range. Anything else refuses the start naming the variable.
 */
internal class WhisperConfigRequestCapsTest {

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://localhost:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    @Test
    fun `absent means the defaults`() {
        val config = WhisperConfig.fromEnv(baseEnv)
        assertEquals("whisper-server: the default total body cap is 26 MiB", 27_262_976, config.maxRequestBodyBytes)
        assertEquals("whisper-server: the default total queue cap", 200, config.maxQueuedJobs)
        assertEquals("whisper-server: the default per account queue cap", 20, config.maxQueuedJobsPerAccount)
    }

    @Test
    fun `whole numbers in range are taken and surrounding blanks are trimmed`() {
        val config = WhisperConfig.fromEnv(
            baseEnv + mapOf(
                WhisperConfig.ENV_MAX_REQUEST_BODY to " 1024 ",
                WhisperConfig.ENV_MAX_QUEUED_JOBS to "7",
                WhisperConfig.ENV_MAX_QUEUED_JOBS_PER_ACCOUNT to "3",
            ),
        )
        assertEquals("whisper-server: the body cap", 1024, config.maxRequestBodyBytes)
        assertEquals("whisper-server: the total queue cap", 7, config.maxQueuedJobs)
        assertEquals("whisper-server: the per account queue cap", 3, config.maxQueuedJobsPerAccount)
    }

    @Test
    fun `blank, zero, negative, above the range and non numbers refuse naming the variable`() {
        val cases = listOf(
            WhisperConfig.ENV_MAX_REQUEST_BODY to listOf("", "  ", "0", "-1", "2.5", "two", "67108865"),
            WhisperConfig.ENV_MAX_QUEUED_JOBS to listOf("", "0", "-1", "x", "100001"),
            WhisperConfig.ENV_MAX_QUEUED_JOBS_PER_ACCOUNT to listOf("", "0", "-1", "x", "100001"),
        )
        for ((name, values) in cases) {
            for (bad in values) {
                val message = try {
                    WhisperConfig.fromEnv(baseEnv + (name to bad))
                    fail("whisper-server: $name '$bad' must refuse the start")
                    ""
                } catch (refused: IllegalStateException) {
                    refused.message.orEmpty()
                }
                assertTrue(
                    "whisper-server: the refusal of $name '$bad' must name the variable: $message",
                    message.contains(name),
                )
            }
        }
    }

    @Test
    fun `toString shows the cap settings and hides the service key`() {
        val config = WhisperConfig.fromEnv(
            baseEnv + mapOf(
                WhisperConfig.ENV_MAX_REQUEST_BODY to "1024",
                WhisperConfig.ENV_MAX_QUEUED_JOBS to "7",
                WhisperConfig.ENV_MAX_QUEUED_JOBS_PER_ACCOUNT to "3",
            ),
        )
        val text = config.toString()
        assertTrue("whisper-server: toString must show the body cap", text.contains("maxRequestBodyBytes=1024"))
        assertTrue("whisper-server: toString must show the total queue cap", text.contains("maxQueuedJobs=7"))
        assertTrue("whisper-server: toString must show the account cap", text.contains("maxQueuedJobsPerAccount=3"))
        assertFalse("whisper-server: toString must not print the service key", text.contains("svc-key"))
        assertTrue("whisper-server: toString must keep the key marker", text.contains("syncApiServiceKey=<redacted>"))
    }

    @Test
    fun `the variables are spelled as documented`() {
        assertEquals("BREAKER_WHISPER_MAX_BODY_BYTES", WhisperConfig.ENV_MAX_REQUEST_BODY)
        assertEquals("BREAKER_WHISPER_MAX_QUEUED_JOBS", WhisperConfig.ENV_MAX_QUEUED_JOBS)
        assertEquals("BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT", WhisperConfig.ENV_MAX_QUEUED_JOBS_PER_ACCOUNT)
    }
}
