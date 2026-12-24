package dev.breaker.server.whisper.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * BREAKER_WHISPER_FORWARD_TIMEOUT_S: optional, default 300; a present value must be a whole number of
 * seconds in 10..3600. Anything else refuses the start with a message naming the variable.
 */
internal class WhisperConfigForwardTimeoutTest {

    private val name = "BREAKER_WHISPER_FORWARD_TIMEOUT_S"

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    @Test
    fun `absent means three hundred seconds`() {
        assertEquals("whisper-server: the default forward timeout", 300, WhisperConfig.fromEnv(baseEnv).forwardTimeoutSeconds)
    }

    @Test
    fun `both edges of the range and a padded value are taken`() {
        for ((raw, expected) in listOf("10" to 10, "3600" to 3600, " 300 " to 300, "77" to 77)) {
            val config = WhisperConfig.fromEnv(baseEnv + (name to raw))
            assertEquals("whisper-server: forward timeout '$raw'", expected, config.forwardTimeoutSeconds)
        }
    }

    @Test
    fun `a value outside the range, a blank and no whole number refuse naming the variable`() {
        for (bad in listOf("9", "3601", "0", "-1", "", "  ", "5m", "300.5")) {
            val message = try {
                WhisperConfig.fromEnv(baseEnv + (name to bad))
                fail("whisper-server: forward timeout '$bad' must refuse the start")
                ""
            } catch (refused: IllegalStateException) {
                refused.message.orEmpty()
            }
            assertTrue("whisper-server: the refusal of '$bad' must name $name: $message", message.contains(name))
        }
    }

    @Test
    fun `toString shows the forward timeout`() {
        val text = WhisperConfig.fromEnv(baseEnv + (name to "77")).toString()
        assertTrue("whisper-server: toString must show the forward timeout: $text", text.contains("forwardTimeoutSeconds=77"))
    }

    @Test
    fun `the variable is spelled as documented`() {
        assertEquals(name, WhisperConfig.ENV_FORWARD_TIMEOUT)
    }
}
