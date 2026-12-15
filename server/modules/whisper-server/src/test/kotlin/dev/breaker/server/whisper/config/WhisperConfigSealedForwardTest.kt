package dev.breaker.server.whisper.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * BREAKER_WHISPER_SEALED_RETENTION_S (default 86400, range 60..604800 seconds) and
 * BREAKER_WHISPER_SEALED_RETRY_S (default 30, range 1..3600 seconds): optional and trimmed. A present
 * value that is blank, not a number or outside its range refuses the start with a message that names
 * the variable and carries the raw value.
 */
internal class WhisperConfigSealedForwardTest {

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    /** The refusal message of a start with [env]; a start that is not refused fails the test. */
    private fun refusalOf(env: Map<String, String>): String =
        try {
            WhisperConfig.fromEnv(env)
            fail("whisper-server: the start must be refused for the sealed forward settings")
            ""
        } catch (refused: IllegalStateException) {
            refused.message.orEmpty()
        }

    @Test
    fun `absent means one day for the retention and thirty seconds for the retry`() {
        val config = WhisperConfig.fromEnv(baseEnv)
        assertEquals("whisper-server: the retention default is 86400 seconds", 86_400, config.sealedRetentionSeconds)
        assertEquals("whisper-server: the retry default is 30 seconds", 30, config.sealedRetrySeconds)
        assertEquals("whisper-server: the named retention default", 86_400, WhisperConfig.DEFAULT_SEALED_RETENTION_SECONDS)
        assertEquals("whisper-server: the named retry default", 30, WhisperConfig.DEFAULT_SEALED_RETRY_SECONDS)
    }

    @Test
    fun `present values are taken and surrounding blanks are trimmed`() {
        val config = WhisperConfig.fromEnv(
            baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to " 120 ") + (WhisperConfig.ENV_SEALED_RETRY to " 7 "),
        )
        assertEquals("whisper-server: the trimmed retention", 120, config.sealedRetentionSeconds)
        assertEquals("whisper-server: the trimmed retry", 7, config.sealedRetrySeconds)
    }

    @Test
    fun `the retention edges 60 and 604800 are taken`() {
        for (edge in listOf(60, 604_800)) {
            val config = WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to edge.toString()))
            assertEquals("whisper-server: the retention $edge must be taken", edge, config.sealedRetentionSeconds)
        }
    }

    @Test
    fun `the retention one step outside its edges is refused with the variable and the raw value`() {
        assertEquals(
            "whisper-server: retention 59 must be refused at the bottom edge",
            "BREAKER_WHISPER_SEALED_RETENTION_S must be at least 60: 59",
            refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to "59")),
        )
        assertEquals(
            "whisper-server: retention 604801 must be refused at the top edge",
            "BREAKER_WHISPER_SEALED_RETENTION_S must be at most 604800: 604801",
            refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to "604801")),
        )
    }

    @Test
    fun `the retry edges 1 and 3600 are taken`() {
        for (edge in listOf(1, 3_600)) {
            val config = WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_SEALED_RETRY to edge.toString()))
            assertEquals("whisper-server: the retry $edge must be taken", edge, config.sealedRetrySeconds)
        }
    }

    @Test
    fun `the retry one step outside its edges is refused with the variable and the raw value`() {
        assertEquals(
            "whisper-server: retry 0 must be refused at the bottom edge",
            "BREAKER_WHISPER_SEALED_RETRY_S must be at least 1: 0",
            refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETRY to "0")),
        )
        assertEquals(
            "whisper-server: retry 3601 must be refused at the top edge",
            "BREAKER_WHISPER_SEALED_RETRY_S must be at most 3600: 3601",
            refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETRY to "3601")),
        )
    }

    @Test
    fun `blank and non-number values refuse naming their variable and carrying the raw value`() {
        for (variable in listOf(WhisperConfig.ENV_SEALED_RETENTION, WhisperConfig.ENV_SEALED_RETRY)) {
            for (raw in listOf("", " ", "abc", "1.5")) {
                assertEquals(
                    "whisper-server: $variable '$raw' must be refused as not a number",
                    "$variable is not a number: $raw",
                    refusalOf(baseEnv + (variable to raw)),
                )
            }
        }
    }

    @Test
    fun `a negative value refuses below the minimum naming its variable and carrying the raw value`() {
        val retentionMessage = refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to "-1"))
        assertTrue(
            "whisper-server: a negative retention must be refused below its minimum: $retentionMessage",
            retentionMessage == "BREAKER_WHISPER_SEALED_RETENTION_S must be at least 60: -1",
        )
        val retryMessage = refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETRY to "-1"))
        assertTrue(
            "whisper-server: a negative retry must be refused below its minimum: $retryMessage",
            retryMessage == "BREAKER_WHISPER_SEALED_RETRY_S must be at least 1: -1",
        )
    }

    @Test
    fun `the two values parse independently and a bad one names only itself`() {
        val onlyRetention = WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to "120"))
        assertEquals("whisper-server: the retention 120 with the retry absent keeps the retry default", 30, onlyRetention.sealedRetrySeconds)
        val onlyRetry = WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_SEALED_RETRY to "7"))
        assertEquals("whisper-server: the retry 7 with the retention absent keeps the retention default", 86_400, onlyRetry.sealedRetentionSeconds)

        val badRetry = refusalOf(baseEnv + (WhisperConfig.ENV_SEALED_RETENTION to "120") + (WhisperConfig.ENV_SEALED_RETRY to "0"))
        assertTrue(
            "whisper-server: a bad retry with a good retention must name the retry only: $badRetry",
            badRetry.startsWith("BREAKER_WHISPER_SEALED_RETRY_S ") && !badRetry.contains("RETENTION"),
        )
    }

    @Test
    fun `toString shows both numbers and still hides the service key`() {
        val config = WhisperConfig.fromEnv(
            baseEnv +
                (WhisperConfig.ENV_SEALED_RETENTION to "120") +
                (WhisperConfig.ENV_SEALED_RETRY to "7") +
                (WhisperConfig.ENV_SYNC_API_SERVICE_KEY to "svc-key-7f3a"),
        )
        val text = config.toString()
        assertTrue("whisper-server: toString must show the retention", text.contains("sealedRetentionSeconds=120"))
        assertTrue("whisper-server: toString must show the retry", text.contains("sealedRetrySeconds=7"))
        assertFalse("whisper-server: toString must not print the service key", text.contains("svc-key-7f3a"))
        assertTrue("whisper-server: toString must keep the redacted key marker", text.contains("syncApiServiceKey=<redacted>"))
    }
}
