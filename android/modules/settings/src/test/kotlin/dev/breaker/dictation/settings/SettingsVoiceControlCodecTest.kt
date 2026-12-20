package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.model.VoiceSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The codec keys for the two voice settings: every value survives a round trip,
 * the keys are written under their literal names, and the enum names (not the
 * ordinals) are what is written.
 */
class SettingsVoiceControlCodecTest {

    @Test
    fun `every listen-when value survives encode then decode`() {
        for (value in listOf(VoiceListenWhen.ALWAYS, VoiceListenWhen.KEYBOARD_ONLY)) {
            val decoded = SettingsPropertiesCodec.decode(
                SettingsPropertiesCodec.encode(AppSettings(voiceListenWhen = value)),
            )

            assertEquals("voiceListenWhen $value", value, decoded.voiceListenWhen)
        }
    }

    @Test
    fun `every sensitivity value survives encode then decode`() {
        for (value in listOf(VoiceSensitivity.LOW, VoiceSensitivity.NORMAL, VoiceSensitivity.HIGH)) {
            val decoded = SettingsPropertiesCodec.decode(
                SettingsPropertiesCodec.encode(AppSettings(voiceSensitivity = value)),
            )

            assertEquals("voiceSensitivity $value", value, decoded.voiceSensitivity)
        }
    }

    @Test
    fun `the encoded file holds the two voice keys under their literal names with the enum names`() {
        val props = SettingsPropertiesCodec.encode(
            AppSettings(voiceListenWhen = VoiceListenWhen.KEYBOARD_ONLY, voiceSensitivity = VoiceSensitivity.HIGH),
        )

        assertEquals("voice_listen_when", "KEYBOARD_ONLY", props.getProperty("voice_listen_when"))
        assertEquals("voice_sensitivity", "HIGH", props.getProperty("voice_sensitivity"))
    }

    @Test
    fun `the codec lists both voice keys among the keys it writes`() {
        val written = SettingsPropertiesCodec.writtenKeys()

        assertTrue("voice_listen_when is not among the written keys: $written", written.contains("voice_listen_when"))
        assertTrue("voice_sensitivity is not among the written keys: $written", written.contains("voice_sensitivity"))
    }
}
