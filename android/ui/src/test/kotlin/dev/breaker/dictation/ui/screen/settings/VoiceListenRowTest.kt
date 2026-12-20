package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.SegmentCell
import dev.breaker.dictation.ui.screen.SegmentedRow
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Listens row under the Voice control switch: its words and cells, the stored choice selected, each cell
 * asking for its enum name under the listen key, and the row drawn only while Voice control is on.
 */
class VoiceListenRowTest {

    private fun themeOf(): ThemeState = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    private fun render(settings: AppSettings): Screen = SettingsScreen().render(settings, themeOf(), null)

    private fun nodesOf(s: Screen): List<Node> = s.nodes.flatMap { it.flatten() }

    private fun nodeOf(s: Screen, id: String): Node? = nodesOf(s).firstOrNull { it.id == id }

    private fun cellsOf(s: Screen): List<SegmentCell> =
        (nodeOf(s, VoiceRowIds.LISTENS_CELLS) as? SegmentedRow)?.cells
            ?: throw AssertionError("no listens cells while Voice control is on")

    @Test
    fun `the listens row has its heading, its cells and its line, in that order`() {
        val row = nodeOf(render(NONDEFAULT), VoiceRowIds.LISTENS_ROW) as? Box
            ?: throw AssertionError("no listens row while Voice control is on")
        assertEquals(
            listOf(VoiceRowIds.LISTENS_HEADING, VoiceRowIds.LISTENS_CELLS, VoiceRowIds.LISTENS_HELP),
            row.children.map { it.id },
        )
        assertEquals("Listens", (row.children[0] as Label).text)
        assertEquals(
            "Keyboard up only: the wake phrase is heard only while the keyboard is showing.",
            (row.children[2] as Label).text,
        )
    }

    @Test
    fun `the cells carry their words and their ids`() {
        val cells = cellsOf(render(NONDEFAULT))
        assertEquals(listOf("Anywhere", "Keyboard up only"), cells.map { it.text })
        assertEquals(listOf("settings.listens.ALWAYS", "settings.listens.KEYBOARD_ONLY"), cells.map { it.id })
    }

    @Test
    fun `the selected cell follows the stored choice`() {
        for (mode in VoiceListenWhen.entries) {
            val selected = cellsOf(render(NONDEFAULT.copy(voiceListenWhen = mode))).filter { it.selected }
            assertEquals("stored $mode", listOf(mode.name), selected.map { it.id.removePrefix("settings.listens.") })
        }
    }

    @Test
    fun `each cell asks for its enum name under the listen key`() {
        assertEquals(
            listOf(
                ScreenIntent.SetSetting("voice_listen_when", "ALWAYS"),
                ScreenIntent.SetSetting("voice_listen_when", "KEYBOARD_ONLY"),
            ),
            cellsOf(render(NONDEFAULT)).map { it.intent },
        )
    }

    @Test
    fun `the listens row is hidden while voice control is off and shown when it is on`() {
        val off = render(NONDEFAULT.copy(wakeListening = false))
        assertNull("listens row drawn while Voice control is off", nodeOf(off, VoiceRowIds.LISTENS_ROW))
        assertNull("listens hairline drawn while Voice control is off", nodeOf(off, VoiceRowIds.HAIRLINE_LISTENS))
        val on = render(NONDEFAULT.copy(wakeListening = true))
        assertTrue("no listens row while Voice control is on", nodeOf(on, VoiceRowIds.LISTENS_ROW) != null)
        assertTrue("no listens hairline while Voice control is on", nodeOf(on, VoiceRowIds.HAIRLINE_LISTENS) != null)
    }

    @Test
    fun `the listens row sits directly after the voice control switch and its hairline`() {
        val switches = nodeOf(render(NONDEFAULT), SettingsIds.SWITCHES_BLOCK) as Box
        val ids = switches.children.map { it.id }
        val voice = ids.indexOf(SettingsIds.SWITCH_VOICE)
        assertEquals("the listens hairline after the switch", voice + 1, ids.indexOf(VoiceRowIds.HAIRLINE_LISTENS))
        assertEquals("the listens row after its hairline", voice + 2, ids.indexOf(VoiceRowIds.LISTENS_ROW))
    }
}
