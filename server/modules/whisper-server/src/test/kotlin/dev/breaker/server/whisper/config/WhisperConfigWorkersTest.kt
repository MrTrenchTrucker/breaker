package dev.breaker.server.whisper.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * BREAKER_WHISPER_WORKERS (ADR-052): optional, default 1; a present value must be a whole number
 * in 1..16. Anything else refuses the start with a message naming the variable.
 */
internal class WhisperConfigWorkersTest {

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    @Test
    fun `absent means one worker`() {
        assertEquals(1, WhisperConfig.fromEnv(baseEnv).workers)
    }

    @Test
    fun `a whole number from one to sixteen is taken`() {
        for (value in listOf(1, 2, 16)) {
            val config = WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_WORKERS to value.toString()))
            assertEquals("whisper-server: workers $value", value, config.workers)
        }
    }

    @Test
    fun `surrounding blanks are trimmed`() {
        assertEquals(3, WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_WORKERS to " 3 ")).workers)
    }

    @Test
    fun `blank, zero, negative, above sixteen and non numbers refuse naming the variable`() {
        for (bad in listOf("", "  ", "0", "-1", "17", "2.5", "two", "0x2")) {
            val message = try {
                WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_WORKERS to bad))
                fail("whisper-server: workers '$bad' must refuse the start")
                ""
            } catch (refused: IllegalStateException) {
                refused.message.orEmpty()
            }
            assertTrue(
                "whisper-server: the refusal of '$bad' must name BREAKER_WHISPER_WORKERS: $message",
                message.contains("BREAKER_WHISPER_WORKERS"),
            )
        }
    }

    @Test
    fun `the variable is spelled as documented`() {
        assertEquals("BREAKER_WHISPER_WORKERS", WhisperConfig.ENV_WORKERS)
    }
}
