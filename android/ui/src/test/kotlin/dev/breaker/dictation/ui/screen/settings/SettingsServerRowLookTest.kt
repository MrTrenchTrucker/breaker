package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.SINGLE
import dev.breaker.dictation.ui.testing.THREE_ENTRIES
import dev.breaker.dictation.ui.testing.TWO_ENTRIES
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The kit look of the server address row controls. Remove is the danger look; move up, move down and the add
 * control are the raised look. A control keeps its look when it is unavailable, and availability is unchanged.
 */
class SettingsServerRowLookTest {
    private val screen = SettingsScreen()

    private fun themeOf() = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    private fun renderOf(held: AppSettings): Screen = screen.render(held, themeOf(), null)

    /** The server address controls of [s]: each row's remove and move controls, and the add control. */
    private fun actionsOf(s: Screen): List<Action> = s.nodes.flatMap { it.flatten() }
        .filterIsInstance<Action>()
        .filter { it.id.startsWith(SettingsIds.SERVER_ROW) }

    private fun action(s: Screen, id: String): Action =
        actionsOf(s).firstOrNull { it.id == id } ?: throw AssertionError("no server row action with id $id")

    /** The server row control with the id [id] on [s], or null when that control is not drawn. */
    private fun drawnOrNull(s: Screen, id: String): Action? = actionsOf(s).firstOrNull { it.id == id }

    @Test
    fun `every server row remove control is drawn with the danger look`() {
        val s = renderOf(THREE_ENTRIES)
        for (index in 0 until SERVER_ROW_LIMIT) {
            assertEquals(
                "remove look of row ${index + 1}",
                KitLook.DANGER,
                action(s, serverRowActionId(index, SettingsIds.SERVER_ACTION_REMOVE)).kit,
            )
        }
    }

    @Test
    fun `every server row move up and move down control that is drawn has the raised look`() {
        val s = renderOf(THREE_ENTRIES)
        val moves = actionsOf(s).filter { it.id.contains(".up.") || it.id.contains(".down.") }
        assertTrue("some move control is drawn", moves.isNotEmpty())
        for (move in moves) assertEquals("look of ${move.id}", KitLook.RAISED, move.kit)
    }

    @Test
    fun `the add control is drawn with the raised look`() {
        assertEquals("add look", KitLook.RAISED, action(renderOf(TWO_ENTRIES), SERVER_ROW_ADD_ID).kit)
    }

    @Test
    fun `a single address draws no remove or move control and keeps the add control`() {
        val ids = actionsOf(renderOf(SINGLE)).map { it.id }
        assertTrue(
            "no remove, move up or move down control is drawn",
            ids.none { it.contains(".remove.") || it.contains(".up.") || it.contains(".down.") },
        )
        assertTrue("the add control is drawn", SERVER_ROW_ADD_ID in ids)
    }

    @Test
    fun `the availability of the server row controls is unchanged on two rows`() {
        val two = renderOf(TWO_ENTRIES)
        assertTrue("remove is drawn and available on the first row", drawnOrNull(two, serverRowActionId(0, SettingsIds.SERVER_ACTION_REMOVE))?.enabled == true)
        assertNull("move up is not drawn on the first row", drawnOrNull(two, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_UP)))
        assertTrue("move down is drawn and available on the first row", drawnOrNull(two, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_DOWN))?.enabled == true)
        assertTrue("move up is drawn and available on the last row", drawnOrNull(two, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_UP))?.enabled == true)
        assertNull("move down is not drawn on the last row", drawnOrNull(two, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_DOWN)))
    }

    @Test
    fun `no server row control is drawn with the outlined look`() {
        for (held in listOf(SINGLE, TWO_ENTRIES, THREE_ENTRIES)) {
            val controls = actionsOf(renderOf(held))
            assertTrue("the server row controls are drawn", controls.isNotEmpty())
            assertEquals(
                "outlined server row controls",
                emptyList<String>(),
                controls.filter { it.kit == KitLook.OUTLINED }.map { it.id },
            )
        }
    }
}
