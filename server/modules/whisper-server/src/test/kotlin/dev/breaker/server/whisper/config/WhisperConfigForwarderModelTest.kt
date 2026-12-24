package dev.breaker.server.whisper.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BREAKER_WHISPER_FORWARDER_MODEL: optional, whisper-1 when unset, trimmed, 1 to 128 printable ASCII characters.
 * It is written as it is into the upload, so a line break in it could forge another part. A refusal names the
 * variable and never the value.
 */
internal class WhisperConfigForwarderModelTest {

    private val name = "BREAKER_WHISPER_FORWARDER_MODEL"

    private val baseEnv = mapOf(
        "BREAKER_WHISPER_PORT" to "8080",
        "BREAKER_WHISPER_DB" to "/tmp/test.db",
        "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
        "BREAKER_WHISPER_SYNC_API_URL" to "http://sync-api:8081",
        "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
    )

    private fun modelFor(raw: String): String = WhisperConfig.fromEnv(baseEnv + (name to raw)).forwarderModel

    @Test
    fun `absent means whisper-1`() {
        assertEquals("whisper-server: the default model name", "whisper-1", WhisperConfig.fromEnv(baseEnv).forwarderModel)
    }

    @Test
    fun `a name with a slash, both lengths at the edge and both characters at the edge are taken`() {
        assertEquals("Systran/faster-whisper-small", modelFor("Systran/faster-whisper-small"))
        assertEquals("m", modelFor("m"))
        assertEquals("m".repeat(128), modelFor("m".repeat(128)))
        assertEquals("a b~", modelFor("a b~"))
    }

    @Test
    fun `the value is trimmed before it is measured`() {
        assertEquals("large-v3", modelFor("  large-v3\n"))
        assertEquals("m".repeat(128), modelFor(" " + "m".repeat(128) + " "))
    }

    @Test
    fun `a blank, a too long value and any other character refuse naming the variable and not the value`() {
        for (bad in listOf("", "   ", "SECRET" + "m".repeat(123), "SECRET\r\nX", "SECRET\tX", "SECRET\u007F", "SECRET\u00e9")) {
            val refused = assertThrows("whisper-server: '$bad' must refuse the start", IllegalStateException::class.java) { modelFor(bad) }
            val message = refused.message.orEmpty()
            assertTrue("whisper-server: the refusal must name $name: $message", message.contains(name))
            assertFalse("whisper-server: the refusal must not hold the value: $message", message.contains("SECRET"))
        }
    }

    @Test
    fun `toString shows the model name and the variable is spelled as documented`() {
        val text = WhisperConfig.fromEnv(baseEnv + (name to "large-v3")).toString()
        assertTrue("whisper-server: toString must show the model: $text", text.contains("forwarderModel=large-v3"))
        assertEquals(name, WhisperConfig.ENV_FORWARDER_MODEL)
    }
}
