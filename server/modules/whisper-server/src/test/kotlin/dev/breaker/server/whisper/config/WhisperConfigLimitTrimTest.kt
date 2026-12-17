package dev.breaker.server.whisper.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN and BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN are trimmed
 * before they are parsed, the way BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN and BREAKER_WHISPER_WORKERS
 * are. A padded value is accepted and equals the unpadded value. A blank value refuses naming the
 * variable as not a number. A non-number refuses naming the variable and echoing the value.
 */
internal class WhisperConfigLimitTrimTest {

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    private fun agentLimitOf(raw: String): Int? =
        try {
            WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_AGENT_RATE_LIMIT to raw)).agentRateLimitPerMin
        } catch (refused: IllegalStateException) {
            throw AssertionError("the agent limit '$raw' must be accepted, but it was refused: ${refused.message}", refused)
        }

    private fun userLimitOf(raw: String): Int? =
        try {
            WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_USER_RATE_LIMIT to raw)).userRateLimitPerMin
        } catch (refused: IllegalStateException) {
            throw AssertionError("the user limit '$raw' must be accepted, but it was refused: ${refused.message}", refused)
        }

    private fun agentRefusal(raw: String): String =
        try {
            WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_AGENT_RATE_LIMIT to raw))
            fail("the agent limit '$raw' must refuse the start")
            ""
        } catch (refused: IllegalStateException) {
            refused.message.orEmpty()
        }

    private fun userRefusal(raw: String): String =
        try {
            WhisperConfig.fromEnv(baseEnv + (WhisperConfig.ENV_USER_RATE_LIMIT to raw))
            fail("the user limit '$raw' must refuse the start")
            ""
        } catch (refused: IllegalStateException) {
            refused.message.orEmpty()
        }

    @Test
    fun `agent limit padded with spaces or tabs is accepted and equals the unpadded value`() {
        for ((padded, expected) in listOf("  5  " to 5, "\t10000\n" to 10000)) {
            val unpadded = agentLimitOf(expected.toString())
            assertEquals("the unpadded agent limit $expected must parse", expected, unpadded)
            assertEquals("the padded agent limit '$padded' must equal the unpadded value", unpadded, agentLimitOf(padded))
        }
    }

    @Test
    fun `user limit padded with spaces or tabs is accepted and equals the unpadded value`() {
        for ((padded, expected) in listOf("  5  " to 5, "\t10000\n" to 10000)) {
            val unpadded = userLimitOf(expected.toString())
            assertEquals("the unpadded user limit $expected must parse", expected, unpadded)
            assertEquals("the padded user limit '$padded' must equal the unpadded value", unpadded, userLimitOf(padded))
        }
    }

    @Test
    fun `agent limit empty or blank refuses naming the variable as not a number`() {
        for (blank in listOf("", "   ", "\t")) {
            val message = agentRefusal(blank)
            assertTrue(
                "the refusal of the agent limit '$blank' must name BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN as not a number: $message",
                message.contains("BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN is not a number"),
            )
        }
    }

    @Test
    fun `user limit empty or blank refuses naming the variable as not a number`() {
        for (blank in listOf("", "   ", "\t")) {
            val message = userRefusal(blank)
            assertTrue(
                "the refusal of the user limit '$blank' must name BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN as not a number: $message",
                message.contains("BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN is not a number"),
            )
        }
    }

    @Test
    fun `agent limit non-number refuses naming the variable and echoing the value`() {
        for (bad in listOf("abc", "5 6", "7.5", "0x5")) {
            val message = agentRefusal(bad)
            assertTrue(
                "the refusal of the agent limit '$bad' must read BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN is not a number: $bad, got: $message",
                message.contains("BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN is not a number: $bad"),
            )
        }
    }

    @Test
    fun `user limit non-number refuses naming the variable and echoing the value`() {
        for (bad in listOf("abc", "5 6", "7.5", "0x5")) {
            val message = userRefusal(bad)
            assertTrue(
                "the refusal of the user limit '$bad' must read BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN is not a number: $bad, got: $message",
                message.contains("BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN is not a number: $bad"),
            )
        }
    }
}
