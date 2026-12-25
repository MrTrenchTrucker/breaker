package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeController
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The app can change the model in use while the settings screen is open, when a download ends. The screen keeps a copy
 * of the settings for its rows, and no press on it may save the model of that copy back.
 */
class SettingsSaveKeepsModelInUseTest {
    private val presses: List<ScreenIntent> = listOf(
        ScreenIntent.SetSetting(SettingsIds.KEY_PRELOAD, "true"),
        ScreenIntent.SetSetting(SettingsIds.KEY_VOICE_CONTROL, "false"),
        ScreenIntent.SetRoutingMode("LOCAL"),
        ScreenIntent.SetThemeMode("DARK"),
        ScreenIntent.ToggleTheme,
        ScreenIntent.RemoveServerAddress(1),
    )

    @Test
    fun `no press on the open screen brings the earlier model in use back`() {
        for (press in presses) {
            val store = FakeSettingsStore(NONDEFAULT.copy(modelSize = "small"))
            val handler = SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())
            handler.current()
            store.replaceStored(store.current.copy(modelSize = "parakeet"))
            handler.handle(press)
            assertEquals("$press was not saved", 1, store.saves.size)
            assertEquals("the model in use after $press", "parakeet", store.current.modelSize)
        }
    }
}
