package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.SwitchRow
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Voice control switch row of the settings screen: it is drawn with its words in the switches block, it shows
 * the stored value, a tap asks for the opposite under the key of the wake listening field, and an edit writes that
 * one field and keeps every other field.
 */
class VoiceControlRowTest {

    private val screen = SettingsScreen()
    private val theme = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    private fun render(settings: AppSettings?): Screen = screen.render(settings, theme, null)

    private fun rowOf(s: Screen): SwitchRow? =
        s.nodes.flatMap { it.flatten() }.filterIsInstance<SwitchRow>().firstOrNull { it.id == "settings.voiceControl" }

    private fun writes(intent: ScreenIntent, held: AppSettings): AppSettings? = screen.editFor(intent)?.invoke(held)

    @Test
    fun `the voice control row is drawn in the switches block with its label and its words`() {
        val row: SwitchRow = rowOf(render(NONDEFAULT))
            ?: throw AssertionError("app: no Voice control row is drawn among the settings switches")
        assertEquals("app: the Voice control row has the wrong label", "Voice control (experimental)", row.label)
        assertEquals(
            "app: the Voice control row has the wrong help line",
            "Experimental: it is still being improved and may hear a phrase you did not say. Off: touch only. On: also the spoken wake and send phrases. While it is on, the microphone listens for \"Breaker Breaker\", Android shows its microphone dot, and it uses more battery. Listening may stop while the phone sleeps. Nothing is kept until you say it.",
            row.help,
        )
    }

    @Test
    fun `the voice control row shows the stored value`() {
        val off: SwitchRow = rowOf(render(NONDEFAULT.copy(wakeListening = false)))
            ?: throw AssertionError("app: no Voice control row is drawn")
        val on: SwitchRow = rowOf(render(NONDEFAULT.copy(wakeListening = true)))
            ?: throw AssertionError("app: no Voice control row is drawn")
        assertEquals("app: a stored off showed as on", false, off.on)
        assertEquals("app: a stored on showed as off", true, on.on)
    }

    @Test
    fun `a tap on the voice control row asks for the opposite under the wake listening key`() {
        for (current in listOf(false, true)) {
            val row: SwitchRow = rowOf(render(NONDEFAULT.copy(wakeListening = current)))
                ?: throw AssertionError("app: no Voice control row is drawn")
            assertEquals(
                "app: a tap with the stored value $current does not ask for the opposite under wake_listening",
                ScreenIntent.SetSetting("wake_listening", (!current).toString()),
                row.intent,
            )
        }
    }

    @Test
    fun `an edit writes the toggled value into the wake listening field and keeps every other field`() {
        val held: AppSettings = NONDEFAULT.copy(wakeListening = false)
        assertEquals(
            "app: the Voice control edit did not write the wake listening field alone",
            held.copy(wakeListening = true),
            writes(ScreenIntent.SetSetting("wake_listening", "true"), held),
        )
        assertEquals(
            "app: the Voice control edit did not write off alone",
            held.copy(wakeListening = false),
            writes(ScreenIntent.SetSetting("wake_listening", "false"), held.copy(wakeListening = true)),
        )
    }

    @Test
    fun `a value that is not exactly true or false writes nothing for the voice control row`() {
        for (value in listOf("True", "yes", "", "1", "0")) {
            assertNull(
                "app: the Voice control row accepted the value '$value'",
                writes(ScreenIntent.SetSetting("wake_listening", value), NONDEFAULT),
            )
        }
    }

    @Test
    fun `the voice control row is not drawn while the settings have never been read`() {
        assertNull("app: the Voice control row was drawn from settings that were never read", rowOf(render(null)))
    }
}
