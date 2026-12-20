package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.model.VoiceSensitivity
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.testing.NONDEFAULT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The edits the spoken-phrase settings make: each exact enum name changes only its own field, a value that is
 * not an exact enum name is refused, and the Voice control switch changes neither field.
 */
class VoiceSettingsEditTest {
    private val screen = SettingsScreen()

    /** The result of applying [intent] to [settings], or null when the screen refuses it. */
    private fun applied(intent: ScreenIntent, settings: AppSettings = NONDEFAULT): AppSettings? =
        screen.editFor(intent)?.invoke(settings)

    @Test
    fun `each listening name changes only the listening field`() {
        for (mode in VoiceListenWhen.entries) {
            assertEquals(
                "mode $mode",
                NONDEFAULT.copy(voiceListenWhen = mode),
                applied(ScreenIntent.SetSetting("voice_listen_when", mode.name)),
            )
        }
    }

    @Test
    fun `each sensitivity name changes only the sensitivity field`() {
        for (level in VoiceSensitivity.entries) {
            assertEquals(
                "level $level",
                NONDEFAULT.copy(voiceSensitivity = level),
                applied(ScreenIntent.SetSetting("voice_sensitivity", level.name)),
            )
        }
    }

    @Test
    fun `a value that is not an exact enum name is refused for each key`() {
        for (key in listOf("voice_listen_when", "voice_sensitivity")) {
            for (value in listOf("always", "low", "Keyboard_Only", "KEYBOARD ONLY", "", "  ", "NOPE", "true")) {
                assertNull("key $key value '$value'", applied(ScreenIntent.SetSetting(key, value)))
            }
        }
    }

    @Test
    fun `an enum name under the other key is refused`() {
        assertNull(applied(ScreenIntent.SetSetting("voice_sensitivity", "ALWAYS")))
        assertNull(applied(ScreenIntent.SetSetting("voice_listen_when", "HIGH")))
    }

    @Test
    fun `the voice control switch off changes neither voice field`() {
        for (listen in VoiceListenWhen.entries) {
            for (level in VoiceSensitivity.entries) {
                val held = NONDEFAULT.copy(wakeListening = true, voiceListenWhen = listen, voiceSensitivity = level)
                assertEquals(
                    "listen $listen, sensitivity $level",
                    held.copy(wakeListening = false),
                    applied(ScreenIntent.SetSetting("wake_listening", "false"), held),
                )
            }
        }
    }

    @Test
    fun `a listening change keeps the switch and the sensitivity unchanged`() {
        val held = NONDEFAULT.copy(wakeListening = false, voiceSensitivity = VoiceSensitivity.LOW)
        assertEquals(
            held.copy(voiceListenWhen = VoiceListenWhen.ALWAYS),
            applied(ScreenIntent.SetSetting("voice_listen_when", "ALWAYS"), held),
        )
    }
}
