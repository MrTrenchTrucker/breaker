package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.WakeGestureMode
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.testing.SINGLE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which intents the settings screen turns into a change, and which it refuses.
 *
 * The screen draws a control for three switches and for the routing mode, so a
 * request for anything else has no row behind it and is refused rather than
 * applied. A value other than the exact text a switch sends is refused as well:
 * a half-understood request would be saved as though the user had made it.
 */
class SettingsScreenEditTest {
    private val screen = SettingsScreen()

    /** The result of applying [intent] to [settings], or null when the screen refuses it. */
    private fun applied(intent: ScreenIntent, settings: AppSettings = NONDEFAULT): AppSettings? =
        screen.editFor(intent)?.invoke(settings)

    @Test
    fun `each switch key changes exactly its own field and keeps every other field`() {
        val cases = listOf(
            Triple("preloadModel", true, NONDEFAULT.copy(preloadModel = true)),
            Triple("preloadModel", false, NONDEFAULT.copy(preloadModel = false)),
            Triple("formattingEnabled", true, NONDEFAULT.copy(formattingEnabled = true)),
            Triple("formattingEnabled", false, NONDEFAULT.copy(formattingEnabled = false)),
            Triple("wake_listening", true, NONDEFAULT.copy(wakeListening = true)),
            Triple("wake_listening", false, NONDEFAULT.copy(wakeListening = false)),
        )
        for ((key, value, expected) in cases) {
            assertEquals(
                "key $key set to $value",
                expected,
                applied(ScreenIntent.SetSetting(key, value.toString())),
            )
        }
    }

    @Test
    fun `each wake-gesture mode changes exactly the mode field and keeps every other field`() {
        val cases = listOf(
            Pair(WakeGestureMode.ALWAYS, NONDEFAULT.copy(wakeGestureMode = WakeGestureMode.ALWAYS)),
            Pair(WakeGestureMode.KEYBOARD_ONLY, NONDEFAULT.copy(wakeGestureMode = WakeGestureMode.KEYBOARD_ONLY)),
            Pair(WakeGestureMode.OFF, NONDEFAULT.copy(wakeGestureMode = WakeGestureMode.OFF)),
        )
        for ((mode, expected) in cases) {
            assertEquals(
                "mode $mode",
                expected,
                applied(ScreenIntent.SetSetting("wake_gesture_mode", mode.name)),
            )
        }
    }

    @Test
    fun `a routing mode changes the mode and keeps every other field`() {
        for (mode in SttMode.entries) {
            assertEquals(
                "mode $mode",
                NONDEFAULT.copy(mode = mode),
                applied(ScreenIntent.SetRoutingMode(mode.name)),
            )
        }
    }

    @Test
    fun `a change is a copy of the settings handed in, not the defaults`() {
        val otherUrl = "https://other.example.invalid"
        val held = SINGLE.copy(language = "fr", serverUrl = otherUrl, preloadModel = true)
        val changed = applied(ScreenIntent.SetSetting("preloadModel", "false"), held)
        assertEquals(held.copy(preloadModel = false), changed)
        assertEquals("fr", changed?.language)
        assertEquals(otherUrl, changed?.serverUrl)
    }

    @Test
    fun `a value that is not exactly what a switch sends is refused`() {
        for (key in listOf("preloadModel", "wake_gesture_mode", "formattingEnabled", "wake_listening")) {
            for (value in listOf("True", "yes", "", "  ", "1", "0", "on", "off")) {
                assertNull("key $key value '$value'", applied(ScreenIntent.SetSetting(key, value)))
            }
        }
    }

    @Test
    fun `a key the screen offers no switch for is refused`() {
        for (key in listOf(
            "language",
            "modelSize",
            "serverUrl",
            "apiKeyRef",
            "tilePosition",
            "mode",
            "themeMode",
            "PreloadModel",
            "preloadmodel",
            "",
        )) {
            assertNull("key '$key'", applied(ScreenIntent.SetSetting(key, "true")))
        }
    }

    @Test
    fun `a routing mode is matched by its exact name only`() {
        // "AUTO" is an exact name and is applied, as the sibling test above asserts for every entry;
        // only a name in another case or no mode at all is refused here.
        for (name in listOf("local", "Local", "aUTO", "server", "", "NOPE", "AUTO, LOCAL")) {
            assertNull("routing mode '$name'", applied(ScreenIntent.SetRoutingMode(name)))
        }
    }

    @Test
    fun `the theme intents belong to the theme controller, not to this screen`() {
        assertNull(screen.editFor(ScreenIntent.ToggleTheme))
        assertNull(screen.editFor(ScreenIntent.UseSystemTheme))
        for (mode in listOf("SYSTEM", "LIGHT", "DARK")) {
            assertNull("theme mode $mode", screen.editFor(ScreenIntent.SetThemeMode(mode)))
        }
    }
}
