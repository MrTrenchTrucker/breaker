package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The handler says whether the screen it built last shows the voice phrases as downloading. The host places the
 * phrases' bar by that answer, so it must be the one the row is drawn from.
 */
class SettingsPhraseDownloadingTest {

    private val store = FakeSettingsStore(NONDEFAULT.copy(wakeListening = true))
    private val handler = SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())

    @Test
    fun `nothing downloads before the app gives a reading`() {
        assertFalse(handler.phrasesDownloading)
        handler.current()
        assertFalse(handler.phrasesDownloading)
    }

    private fun drawnWith(row: PhraseRow?): Boolean {
        handler.showingPhrases { row }
        handler.current()
        return handler.phrasesDownloading
    }

    @Test
    fun `a drawn row that downloads has the bar`() {
        assertTrue("the first download", drawnWith(PhraseRow.Downloading(18)))
        assertTrue("another size", drawnWith(PhraseRow.Downloading(7)))
    }

    @Test
    fun `a drawn row that does not download has no bar, also right after a download`() {
        for (row in listOf(PhraseRow.Ready, PhraseRow.Ask(18), PhraseRow.Missing, null)) {
            assertTrue("the download before $row", drawnWith(PhraseRow.Downloading(18)))
            assertFalse("the bar with $row", drawnWith(row))
        }
    }

    @Test
    fun `the answer changes with the drawing and not before it`() {
        var now: PhraseRow = PhraseRow.Downloading(18)
        handler.showingPhrases { now }
        assertFalse("nothing is drawn yet", handler.phrasesDownloading)
        handler.current()
        assertTrue(handler.phrasesDownloading)
        now = PhraseRow.Ready
        assertTrue("the drawn row still says downloading", handler.phrasesDownloading)
        handler.current()
        assertFalse(handler.phrasesDownloading)
    }

    @Test
    fun `a screen drawn for an intent gives the answer too`() {
        var now: PhraseRow = PhraseRow.Missing
        handler.showingPhrases { now }
        handler.current()
        now = PhraseRow.Downloading(18)
        handler.handle(ScreenIntent.ToggleTheme)
        assertTrue(handler.phrasesDownloading)
    }

    @Test
    fun `the app is asked once for each drawing`() {
        var asked = 0
        handler.showingPhrases {
            asked++
            PhraseRow.Downloading(18)
        }
        handler.current()
        assertTrue(handler.phrasesDownloading)
        assertEquals("the readings of one drawing", 1, asked)
        handler.handle(ScreenIntent.ToggleTheme)
        assertTrue(handler.phrasesDownloading)
        assertEquals("the readings of two drawings", 2, asked)
    }
}
