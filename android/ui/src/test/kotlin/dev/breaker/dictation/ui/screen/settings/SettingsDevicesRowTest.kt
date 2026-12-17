package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.screen.home.HomeActions
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the settings screen draws for the Devices row. The row is drawn only when the caller asks for it
 * through devicesShown; with that flag off the tree is the one drawn before the row existed, node for node.
 */
class SettingsDevicesRowTest {

    private val screen = SettingsScreen()

    private val rowId = "settings.account.devices"

    private val gapId = "settings.gap.devices"

    private fun themeOf() = ThemeState(StoredThemeMode.LIGHT, dev.breaker.shared.tokens.ThemeMode.LIGHT, true)

    private fun nodesOf(s: Screen): List<Node> = s.nodes.flatMap { it.flatten() }

    @Test
    fun `the default render draws no devices row and the same node ids as the flag off`() {
        val default = screen.render(NONDEFAULT, themeOf(), notice = null)
        val off = screen.render(NONDEFAULT, themeOf(), notice = null, devicesShown = false)
        assertFalse("settings: the default render must not draw the devices row: ${nodesOf(default).map { it.id }}",
            nodesOf(default).any { it.id == rowId || it.id == gapId })
        assertEquals("settings: the default render must draw the same node ids as the flag off",
            nodesOf(off).map { it.id }, nodesOf(default).map { it.id })
    }

    @Test
    fun `the flag on draws the devices row with its words, its intent and the gap before it`() {
        val s = screen.render(NONDEFAULT, themeOf(), notice = null, devicesShown = true)
        val every = nodesOf(s)
        val row = every.filterIsInstance<Action>().firstOrNull { it.id == rowId }
        assertNotNull("settings: the devices row is not drawn with the flag on: ${every.map { it.id }}", row)
        assertEquals("settings: the devices row text", "Devices", row!!.text)
        assertEquals("settings: the devices row intent", ScreenIntent.Home(HomeActions.DEVICES), row.intent)
        assertTrue("settings: the gap before the devices row is not drawn", every.any { it.id == gapId })
    }
}
