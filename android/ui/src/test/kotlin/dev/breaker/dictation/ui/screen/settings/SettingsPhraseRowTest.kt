package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The voice phrases' row under the Voice control switch: the approved words and the one button of each state, its
 * place directly under the switch, and nothing at all while the switch is off or the app gives no reading.
 */
class SettingsPhraseRowTest {

    private val on = NONDEFAULT.copy(wakeListening = true)
    private val off = NONDEFAULT.copy(wakeListening = false)

    private val everyRow: List<PhraseRow> =
        listOf(PhraseRow.Ready, PhraseRow.Downloading(18), PhraseRow.Ask(18), PhraseRow.Missing)

    private fun render(voiceOn: Boolean, phrases: PhraseRow?): Screen = SettingsScreen().render(
        settings = if (voiceOn) on else off,
        theme = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true),
        notice = null,
        phrases = phrases,
    )

    private fun ids(screen: Screen): List<String> = screen.nodes.flatMap { it.flatten() }.map { it.id }

    private fun rowOf(state: PhraseRow): Box = phraseRow(state, voiceOn = true)[1] as Box

    private fun lineOf(state: PhraseRow): String = (rowOf(state).children[0] as Label).text

    private fun buttonsOf(state: PhraseRow): List<Action> = rowOf(state).children.filterIsInstance<Action>()

    @Test
    fun `ready phrases say so and offer nothing`() {
        assertEquals("The voice phrases are ready.", lineOf(PhraseRow.Ready))
        assertEquals(emptyList<Action>(), buttonsOf(PhraseRow.Ready))
    }

    @Test
    fun `a running download names its size and offers nothing`() {
        assertEquals("Downloading the voice phrases (about 18 MB).", lineOf(PhraseRow.Downloading(18)))
        assertEquals("Downloading the voice phrases (about 7 MB).", lineOf(PhraseRow.Downloading(7)))
        assertEquals(emptyList<Action>(), buttonsOf(PhraseRow.Downloading(18)))
    }

    @Test
    fun `missing phrases on mobile data are asked for with their size`() {
        assertEquals("Download the voice phrases (about 18 MB) on mobile data?", lineOf(PhraseRow.Ask(18)))
        assertEquals("Download the voice phrases (about 7 MB) on mobile data?", lineOf(PhraseRow.Ask(7)))
        assertEquals(listOf("Download phrases"), buttonsOf(PhraseRow.Ask(18)).map { it.text })
    }

    @Test
    fun `missing phrases on another network are named as missing, with the button`() {
        assertEquals("The voice phrases are missing.", lineOf(PhraseRow.Missing))
        assertEquals(listOf("Download phrases"), buttonsOf(PhraseRow.Missing).map { it.text })
    }

    @Test
    fun `the button is the speech model's kind and asks for the phrases`() {
        val button = buttonsOf(PhraseRow.Ask(18)).single()
        assertEquals("settings.phrases.download", button.id)
        assertTrue("the download button must take a press", button.enabled)
        assertEquals(ScreenIntent.Setup("phrases-download"), button.intent)
        assertEquals(KitLook.RAISED, button.kit)
        assertEquals(Emphasis.PRIMARY, button.emphasis)
    }

    @Test
    fun `the row is a hairline and one box with its line first`() {
        for (state in everyRow) {
            val nodes: List<Node> = phraseRow(state, voiceOn = true)
            assertEquals("$state", 2, nodes.size)
            assertEquals("$state", TrimStripe("settings.hairline.phrases"), nodes[0])
            assertEquals("$state", "settings.phrases", nodes[1].id)
            assertEquals("$state", "settings.phrases.line", (nodes[1] as Box).children[0].id)
        }
    }

    @Test
    fun `the row stands directly under the Voice control switch and before the Listens row`() {
        for (state in everyRow) {
            val switches = render(voiceOn = true, phrases = state).nodes.flatMap { it.flatten() }
                .first { it.id == SettingsIds.SWITCHES_BLOCK } as Box
            val children = switches.children.map { it.id }
            val voice = children.indexOf(SettingsIds.SWITCH_VOICE)
            assertEquals(
                "$state",
                listOf(
                    SettingsIds.SWITCH_VOICE, "settings.hairline.phrases", "settings.phrases",
                    VoiceRowIds.HAIRLINE_LISTENS, VoiceRowIds.LISTENS_ROW,
                ),
                children.subList(voice, voice + 5),
            )
        }
    }

    @Test
    fun `nothing is drawn while the switch is off`() {
        for (state in everyRow) {
            assertEquals("$state", emptyList<Node>(), phraseRow(state, voiceOn = false))
            assertEquals("$state", ids(render(voiceOn = false, phrases = null)), ids(render(voiceOn = false, phrases = state)))
        }
    }

    @Test
    fun `with no reading the screen is the one without the argument`() {
        assertEquals(emptyList<Node>(), phraseRow(null, voiceOn = true))
        val without = SettingsScreen().render(on, ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true), null)
        assertEquals(without, render(voiceOn = true, phrases = null))
    }

    @Test
    fun `each number of the app has its row and any other number has none`() {
        assertEquals(PhraseRow.Ready, phraseRowOf(DownloadControl.PHRASES_READY, 18))
        assertEquals(PhraseRow.Downloading(18), phraseRowOf(DownloadControl.PHRASES_DOWNLOADING, 18))
        assertEquals(PhraseRow.Ask(18), phraseRowOf(DownloadControl.PHRASES_ASK, 18))
        assertEquals(PhraseRow.Missing, phraseRowOf(DownloadControl.PHRASES_MISSING, 18))
        assertNull(phraseRowOf(0, 18))
        assertNull(phraseRowOf(5, 18))
    }
}
