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
import org.junit.Assert.assertFalse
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
    fun `every server row move up and move down control is drawn with the raised look`() {
        val s = renderOf(THREE_ENTRIES)
        for (index in 0 until SERVER_ROW_LIMIT) {
            assertEquals(
                "move up look of row ${index + 1}",
                KitLook.RAISED,
                action(s, serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_UP)).kit,
            )
            assertEquals(
                "move down look of row ${index + 1}",
                KitLook.RAISED,
                action(s, serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_DOWN)).kit,
            )
        }
    }

    @Test
    fun `the add control is drawn with the raised look`() {
        assertEquals("add look", KitLook.RAISED, action(renderOf(TWO_ENTRIES), SERVER_ROW_ADD_ID).kit)
    }

    @Test
    fun `an unavailable remove keeps the danger look and an unavailable move up keeps the raised look`() {
        val one = renderOf(SINGLE)
        val remove = action(one, serverRowActionId(0, SettingsIds.SERVER_ACTION_REMOVE))
        assertFalse("remove is unavailable on the only row", remove.enabled)
        assertEquals("the unavailable remove keeps the danger look", KitLook.DANGER, remove.kit)
        val up = action(one, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_UP))
        assertFalse("move up is unavailable on the first row", up.enabled)
        assertEquals("the unavailable move up keeps the raised look", KitLook.RAISED, up.kit)
    }

    @Test
    fun `the availability of the server row controls is unchanged on two rows`() {
        val two = renderOf(TWO_ENTRIES)
        assertTrue("remove is available on the first row", action(two, serverRowActionId(0, SettingsIds.SERVER_ACTION_REMOVE)).enabled)
        assertFalse("move up is unavailable on the first row", action(two, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_UP)).enabled)
        assertTrue("move down is available on the first row", action(two, serverRowActionId(0, SettingsIds.SERVER_ACTION_MOVE_DOWN)).enabled)
        assertTrue("move up is available on the last row", action(two, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_UP)).enabled)
        assertFalse("move down is unavailable on the last row", action(two, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_DOWN)).enabled)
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
