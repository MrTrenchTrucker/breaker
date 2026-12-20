package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.core.model.VoiceSensitivity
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
 * The Sensitivity row under the Voice control switch: its words and cells, the stored level selected, each cell
 * asking for its enum name under the sensitivity key, and the row drawn only while Voice control is on.
 */
class VoiceSensitivityRowTest {

    private fun themeOf(): ThemeState = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    private fun render(settings: AppSettings): Screen = SettingsScreen().render(settings, themeOf(), null)

    private fun nodesOf(s: Screen): List<Node> = s.nodes.flatMap { it.flatten() }

    private fun nodeOf(s: Screen, id: String): Node? = nodesOf(s).firstOrNull { it.id == id }

    private fun cellsOf(s: Screen): List<SegmentCell> =
        (nodeOf(s, VoiceRowIds.SENSITIVITY_CELLS) as? SegmentedRow)?.cells
            ?: throw AssertionError("no sensitivity cells while Voice control is on")

    @Test
    fun `the sensitivity row has its heading, its cells and its line, in that order`() {
        val row = nodeOf(render(NONDEFAULT), VoiceRowIds.SENSITIVITY_ROW) as? Box
            ?: throw AssertionError("no sensitivity row while Voice control is on")
        assertEquals(
            listOf(VoiceRowIds.SENSITIVITY_HEADING, VoiceRowIds.SENSITIVITY_CELLS, VoiceRowIds.SENSITIVITY_HELP),
            row.children.map { it.id },
        )
        assertEquals("Sensitivity", (row.children[0] as Label).text)
        assertEquals(
            "Higher hears the phrases more often and may hear them by mistake.",
            (row.children[2] as Label).text,
        )
    }

    @Test
    fun `the cells carry their words and their ids`() {
        val cells = cellsOf(render(NONDEFAULT))
        assertEquals(listOf("Low", "Normal", "High"), cells.map { it.text })
        assertEquals(
            listOf("settings.sensitivity.LOW", "settings.sensitivity.NORMAL", "settings.sensitivity.HIGH"),
            cells.map { it.id },
        )
    }

    @Test
    fun `the selected cell follows the stored level`() {
        for (level in VoiceSensitivity.entries) {
            val selected = cellsOf(render(NONDEFAULT.copy(voiceSensitivity = level))).filter { it.selected }
            assertEquals("stored $level", listOf(level.name), selected.map { it.id.removePrefix("settings.sensitivity.") })
        }
    }

    @Test
    fun `each cell asks for its enum name under the sensitivity key`() {
        assertEquals(
            listOf(
                ScreenIntent.SetSetting("voice_sensitivity", "LOW"),
                ScreenIntent.SetSetting("voice_sensitivity", "NORMAL"),
                ScreenIntent.SetSetting("voice_sensitivity", "HIGH"),
            ),
            cellsOf(render(NONDEFAULT)).map { it.intent },
        )
    }

    @Test
    fun `the sensitivity row is hidden while voice control is off and shown when it is on`() {
        val off = render(NONDEFAULT.copy(wakeListening = false))
        assertNull("sensitivity row drawn while Voice control is off", nodeOf(off, VoiceRowIds.SENSITIVITY_ROW))
        assertNull("sensitivity hairline drawn while Voice control is off", nodeOf(off, VoiceRowIds.HAIRLINE_SENSITIVITY))
        val on = render(NONDEFAULT.copy(wakeListening = true))
        assertTrue("no sensitivity row while Voice control is on", nodeOf(on, VoiceRowIds.SENSITIVITY_ROW) != null)
        assertTrue("no sensitivity hairline while Voice control is on", nodeOf(on, VoiceRowIds.HAIRLINE_SENSITIVITY) != null)
    }

    @Test
    fun `the sensitivity row sits directly after the listens row`() {
        val switches = nodeOf(render(NONDEFAULT), SettingsIds.SWITCHES_BLOCK) as Box
        val ids = switches.children.map { it.id }
        val listens = ids.indexOf(VoiceRowIds.LISTENS_ROW)
        assertEquals("the sensitivity hairline after the listens row", listens + 1, ids.indexOf(VoiceRowIds.HAIRLINE_SENSITIVITY))
        assertEquals("the sensitivity row after its hairline", listens + 2, ids.indexOf(VoiceRowIds.SENSITIVITY_ROW))
    }
}
