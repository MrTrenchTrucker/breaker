package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.SINGLE
import dev.breaker.dictation.ui.testing.TWO_ENTRIES
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A server address control is drawn only when it can act. With one stored address the remove, move up and
 * move down controls are not drawn, and one plain line under the list says why. With two or more addresses
 * each drawn control is the one its enabled rule allows. The block is the one the settings screen draws.
 */
class SettingsServerOneAddressTest {
    private fun themeOf() = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    /** The control of [block] with the id [id], or null when that control is not drawn. */
    private fun controlOrNull(block: Box, id: String): Action? =
        block.flatten().filterIsInstance<Action>().firstOrNull { it.id == id }

    /** The plain line that says one address must stay, as drawn in [block]. */
    private fun keepOneLines(block: Box): List<Node> =
        block.flatten().filter { it.id == SettingsIds.SERVER_KEEP_ONE_LINE }

    /** The ids of the remove, move up and move down controls of row [index]. */
    private fun rowControlIds(index: Int): List<String> = listOf(
        serverRowActionId(index, SettingsIds.SERVER_ACTION_REMOVE),
        serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_UP),
        serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_DOWN),
    )

    @Test
    fun `one stored address draws none of the remove up or down controls`() {
        val block = serverAddressBlock(SINGLE, 1, null)
        for (id in rowControlIds(0)) assertNull("no control $id is drawn on the only row", controlOrNull(block, id))
    }

    @Test
    fun `one stored address keeps the add control drawn and pressable`() {
        val block = serverAddressBlock(SINGLE, 1, null)
        assertTrue("the add control is pressable", controlOrNull(block, SERVER_ROW_ADD_ID)?.enabled == true)
    }

    @Test
    fun `one stored address draws the plain line under the list once with its words`() {
        val screen = SettingsScreen().render(SINGLE, themeOf(), null)
        val lines = screen.nodes.flatMap { it.flatten() }.filter { it.id == SettingsIds.SERVER_KEEP_ONE_LINE }
        assertEquals("the line is drawn once", 1, lines.size)
        assertEquals("the line says one address must stay", SettingsTexts.SERVER_ROW_KEEP_ONE, (lines.single() as Label).text)
    }

    @Test
    fun `two stored addresses draw the controls their rules allow and no plain line`() {
        val block = serverAddressBlock(TWO_ENTRIES, 2, null)
        assertTrue(
            "row 1 remove is drawn and pressable",
            controlOrNull(block, serverRowActionId(0, SettingsIds.SERVER_ACTION_REMOVE))?.enabled == true,
        )
        assertNull("row 1 has no move up", controlOrNull(block, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_UP)))
        assertTrue(
            "row 1 move down is drawn and pressable",
            controlOrNull(block, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_DOWN))?.enabled == true,
        )
        assertTrue(
            "row 2 remove is drawn and pressable",
            controlOrNull(block, serverRowActionId(1, SettingsIds.SERVER_ACTION_REMOVE))?.enabled == true,
        )
        assertTrue(
            "row 2 move up is drawn and pressable",
            controlOrNull(block, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_UP))?.enabled == true,
        )
        assertNull("row 2 has no move down", controlOrNull(block, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_DOWN)))
        assertTrue("no plain line with two addresses", keepOneLines(block).isEmpty())
    }

    @Test
    fun `a blank install draws no remove up or down control and no plain line`() {
        val blank = SINGLE.copy(serverUrl = "", serverAddresses = emptyList())
        val block = serverAddressBlock(blank, 1, null)
        for (id in rowControlIds(0)) assertNull("no control $id on a blank row", controlOrNull(block, id))
        assertTrue("no plain line with zero stored addresses", keepOneLines(block).isEmpty())
    }

    @Test
    fun `a blank draft row under one stored address draws only its own remove control`() {
        val block = serverAddressBlock(SINGLE, 2, null)
        assertTrue(
            "the draft row remove follows the enabled rule and is drawn",
            controlOrNull(block, serverRowActionId(1, SettingsIds.SERVER_ACTION_REMOVE))?.enabled == true,
        )
        val notDrawn = rowControlIds(0) +
            listOf(serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_UP), serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_DOWN))
        for (id in notDrawn) assertNull("no control $id is drawn", controlOrNull(block, id))
        assertEquals("the plain line stays while one address is stored", 1, keepOneLines(block).size)
    }
}
