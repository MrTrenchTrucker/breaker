package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The handler asks for the voice phrases at every drawing, once the intent is acted on: the press that turns
 * Voice control on is answered with the row as the app has it then.
 */
class SettingsIntentHandlerPhrasesTest {

    private val store = FakeSettingsStore(NONDEFAULT.copy(wakeListening = true))
    private val handler = SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())

    /** The line of the phrases' row, or null when no row is drawn. */
    private fun lineIn(result: Rendered): String? =
        result.screen.nodes.flatMap { it.flatten() }.filterIsInstance<Label>().firstOrNull { it.id == SettingsPhraseIds.LINE }?.text

    @Test
    fun `a handler that was never told about the phrases draws no row`() {
        assertNull(lineIn(handler.current()))
    }

    @Test
    fun `the reading is asked again at each drawing`() {
        var now: PhraseRow? = PhraseRow.Missing
        handler.showingPhrases { now }
        assertEquals(SettingsTexts.PHRASES_MISSING, lineIn(handler.current()))
        now = PhraseRow.Downloading(18)
        assertEquals(SettingsTexts.phrasesDownloading(18), lineIn(handler.current()))
        now = PhraseRow.Ready
        assertEquals(SettingsTexts.PHRASES_READY, lineIn(handler.current()))
    }

    @Test
    fun `turning Voice control on on mobile data draws the question at once`() {
        handler.showingPhrases { PhraseRow.Ask(18) }
        val off = handler.handle(ScreenIntent.SetSetting(SettingsIds.KEY_VOICE_CONTROL, "false"))
        assertNull("the row must go with the switch", lineIn(off))
        val on = handler.handle(ScreenIntent.SetSetting(SettingsIds.KEY_VOICE_CONTROL, "true"))
        assertEquals("Download the voice phrases (about 18 MB) on mobile data?", lineIn(on))
    }

    @Test
    fun `the reading is taken once the switch is saved, so a download the save starts is on the first drawing`() {
        handler.handle(ScreenIntent.SetSetting(SettingsIds.KEY_VOICE_CONTROL, "false"))
        val savesBefore = store.saves.size
        handler.showingPhrases { if (store.saves.size > savesBefore) PhraseRow.Downloading(18) else PhraseRow.Missing }
        val on = handler.handle(ScreenIntent.SetSetting(SettingsIds.KEY_VOICE_CONTROL, "true"))
        assertEquals(SettingsTexts.phrasesDownloading(18), lineIn(on))
    }
}
