package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.ThemeMode
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.model.VoiceSensitivity
import dev.breaker.dictation.core.model.WakeGestureMode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Properties

/**
 * A settings file written before the voice keys existed. Its other fields must
 * arrive unchanged, and the voice fields take their defaults.
 */
class SettingsVoiceControlMissingKeysTest {

    /** A settings file as an older build wrote it: none of the two voice keys. */
    private fun oldFile(): Properties {
        val props = Properties()
        props.setProperty("mode", "SERVER")
        props.setProperty("model_size", "medium")
        props.setProperty("server_url", "https://box.local")
        props.setProperty("wake_gesture_mode", "OFF")
        props.setProperty("tile_position", "0.25,0.75")
        props.setProperty("language", "de")
        props.setProperty("preload_model", "false")
        props.setProperty("formatting_enabled", "false")
        props.setProperty("theme_mode", "DARK")
        props.setProperty("wake_listening", "true")
        props.setProperty("server_wait_seconds", "30")
        props.setProperty("microphone_asked", "true")
        return props
    }

    @Test
    fun `a settings file without the voice keys keeps every other field`() {
        val loaded = SettingsPropertiesCodec.decode(oldFile())

        assertEquals("mode", SttMode.SERVER, loaded.mode)
        assertEquals("model_size", "medium", loaded.modelSize)
        assertEquals("server_url", "https://box.local", loaded.serverUrl)
        assertEquals("wake_gesture_mode", WakeGestureMode.OFF, loaded.wakeGestureMode)
        assertEquals("tile_position x", 0.25f, loaded.tilePosition.x, 0f)
        assertEquals("tile_position y", 0.75f, loaded.tilePosition.y, 0f)
        assertEquals("language", "de", loaded.language)
        assertEquals("preload_model", false, loaded.preloadModel)
        assertEquals("formatting_enabled", false, loaded.formattingEnabled)
        assertEquals("theme_mode", ThemeMode.DARK, loaded.themeMode)
        assertEquals("wake_listening", true, loaded.wakeListening)
        assertEquals("server_wait_seconds", 30, loaded.serverWaitSeconds)
        assertEquals("microphone_asked", true, loaded.microphoneAsked)
    }

    @Test
    fun `a settings file without the voice keys takes the voice defaults`() {
        val loaded = SettingsPropertiesCodec.decode(oldFile())

        assertEquals("voiceListenWhen", VoiceListenWhen.ALWAYS, loaded.voiceListenWhen)
        assertEquals("voiceSensitivity", VoiceSensitivity.LOW, loaded.voiceSensitivity)
    }

    @Test
    fun `a settings file without the voice keys read and written again gains the two voice keys at their defaults`() {
        val rewritten = SettingsPropertiesCodec.encode(SettingsPropertiesCodec.decode(oldFile()))

        assertEquals("voice_listen_when", "ALWAYS", rewritten.getProperty("voice_listen_when"))
        assertEquals("voice_sensitivity", "LOW", rewritten.getProperty("voice_sensitivity"))
        assertEquals("wake_gesture_mode", "OFF", rewritten.getProperty("wake_gesture_mode"))
    }
}
