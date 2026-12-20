package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.model.VoiceSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Properties

/**
 * The voice control defaults: the model's own default, and what an empty
 * settings file decodes to. The listen-when default is ALWAYS so an existing
 * user sees no change on upgrade.
 */
class SettingsVoiceControlDefaultsTest {

    @Test
    fun `the model default listens always and has low sensitivity`() {
        val defaults = AppSettings()

        assertEquals("voiceListenWhen", VoiceListenWhen.ALWAYS, defaults.voiceListenWhen)
        assertEquals("voiceSensitivity", VoiceSensitivity.LOW, defaults.voiceSensitivity)
    }

    @Test
    fun `an empty settings file decodes to the voice control defaults`() {
        val decoded = SettingsPropertiesCodec.decode(Properties())

        assertEquals("voiceListenWhen", VoiceListenWhen.ALWAYS, decoded.voiceListenWhen)
        assertEquals("voiceSensitivity", VoiceSensitivity.LOW, decoded.voiceSensitivity)
    }

    @Test
    fun `the wake listening switch default is off`() {
        assertFalse("wakeListening must stay off by default", AppSettings().wakeListening)
    }
}
