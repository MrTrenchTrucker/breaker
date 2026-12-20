package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.model.VoiceSensitivity
import dev.breaker.dictation.core.model.WakeGestureMode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Properties

/**
 * A bad or missing voice value costs that key its default and nothing else. Every
 * test starts from a file that holds non-default values for every other key, so a
 * store that dropped the whole file would fail the "costs no other key" checks.
 */
class SettingsVoiceControlFallbackTest {

    private val nonDefault = AppSettings(
        mode = SttMode.SERVER,
        serverUrl = "https://box.local",
        wakeGestureMode = WakeGestureMode.OFF,
        voiceListenWhen = VoiceListenWhen.KEYBOARD_ONLY,
        voiceSensitivity = VoiceSensitivity.HIGH,
    )

    /** The file [nonDefault] encodes to, with [key] set to [raw] (or removed when [raw] is null). */
    private fun fileWith(key: String, raw: String?): Properties {
        val props = SettingsPropertiesCodec.encode(nonDefault)
        if (raw == null) props.remove(key) else props.setProperty(key, raw)
        return props
    }

    @Test
    fun `an unknown listen-when word gives the default and costs no other key`() {
        val loaded = SettingsPropertiesCodec.decode(fileWith("voice_listen_when", "NEVER"))

        assertEquals("voiceListenWhen", VoiceListenWhen.ALWAYS, loaded.voiceListenWhen)
        assertEquals("voiceSensitivity survives", VoiceSensitivity.HIGH, loaded.voiceSensitivity)
        assertEquals("mode survives", SttMode.SERVER, loaded.mode)
        assertEquals("wake gesture survives", WakeGestureMode.OFF, loaded.wakeGestureMode)
        assertEquals("server address survives", "https://box.local", loaded.serverUrl)
    }

    @Test
    fun `an unknown sensitivity word gives the default and costs no other key`() {
        val loaded = SettingsPropertiesCodec.decode(fileWith("voice_sensitivity", "LOUD"))

        assertEquals("voiceSensitivity", VoiceSensitivity.LOW, loaded.voiceSensitivity)
        assertEquals("voiceListenWhen survives", VoiceListenWhen.KEYBOARD_ONLY, loaded.voiceListenWhen)
        assertEquals("mode survives", SttMode.SERVER, loaded.mode)
        assertEquals("wake gesture survives", WakeGestureMode.OFF, loaded.wakeGestureMode)
        assertEquals("server address survives", "https://box.local", loaded.serverUrl)
    }

    @Test
    fun `a blank stored value gives the default for both voice keys`() {
        val loaded = SettingsPropertiesCodec.decode(
            fileWith("voice_listen_when", "").also { it.setProperty("voice_sensitivity", "") },
        )

        assertEquals("voiceListenWhen", VoiceListenWhen.ALWAYS, loaded.voiceListenWhen)
        assertEquals("voiceSensitivity", VoiceSensitivity.LOW, loaded.voiceSensitivity)
    }

    @Test
    fun `an absent voice key gives the default and costs no other key`() {
        val loaded = SettingsPropertiesCodec.decode(fileWith("voice_sensitivity", null))

        assertEquals("voiceSensitivity", VoiceSensitivity.LOW, loaded.voiceSensitivity)
        assertEquals("voiceListenWhen survives", VoiceListenWhen.KEYBOARD_ONLY, loaded.voiceListenWhen)
        assertEquals("wake gesture survives", WakeGestureMode.OFF, loaded.wakeGestureMode)
    }

    /** Both names are non-default, so a case-sensitive match would fall back and fail here. */
    @Test
    fun `a stored name in another case is read as that name`() {
        val loaded = SettingsPropertiesCodec.decode(
            fileWith("voice_listen_when", "keyboard_only").also { it.setProperty("voice_sensitivity", "normal") },
        )

        assertEquals("voiceListenWhen", VoiceListenWhen.KEYBOARD_ONLY, loaded.voiceListenWhen)
        assertEquals("voiceSensitivity", VoiceSensitivity.NORMAL, loaded.voiceSensitivity)
    }
}
