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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the settings screen draws for the change-password row. The row is drawn only when the caller
 * asks for it through changePasswordShown; with that flag off the tree is the one drawn before the row
 * existed, node for node.
 */
class SettingsChangePasswordRowTest {

    private val screen = SettingsScreen()

    private val rowId = "settings.account.changepassword"

    private val gapId = "settings.gap.account"

    private fun themeOf() = ThemeState(StoredThemeMode.LIGHT, dev.breaker.shared.tokens.ThemeMode.LIGHT, true)

    private fun nodesOf(s: Screen): List<Node> = s.nodes.flatMap { it.flatten() }

    @Test
    fun `the default render draws no change password row and the same nodes as the flag off`() {
        val default = screen.render(NONDEFAULT, themeOf(), notice = null)
        val off = screen.render(NONDEFAULT, themeOf(), notice = null, changePasswordShown = false)
        assertFalse("settings: the default render must not draw the row: ${nodesOf(default).map { it.id }}",
            nodesOf(default).any { it.id == rowId })
        assertEquals("settings: the default render must draw the same node ids as the flag off",
            nodesOf(off).map { it.id }, nodesOf(default).map { it.id })
    }

    @Test
    fun `the flag on draws the row with its words, its intent and the gap before it`() {
        val s = screen.render(NONDEFAULT, themeOf(), notice = null, changePasswordShown = true)
        val every = nodesOf(s)
        val row = every.filterIsInstance<Action>().firstOrNull { it.id == rowId }
        assertNotNull("settings: the change password row is not drawn with the flag on: ${every.map { it.id }}", row)
        assertEquals("settings: the change password row text", "Change password", row!!.text)
        assertEquals("settings: the change password row intent", ScreenIntent.Home(HomeActions.CHANGE_PASSWORD), row.intent)
        assertTrue("settings: the gap before the change password row is not drawn", every.any { it.id == gapId })
    }

    @Test
    fun `with the signed-out block the row sits after the signed-out notice and no in-app sign in is drawn`() {
        val s = screen.render(NONDEFAULT, themeOf(), notice = null, signedOut = true, changePasswordShown = true)
        val positions = nodesOf(s).mapIndexed { i, n -> n.id to i }.toMap()
        val notice = positions["settings.signedout.notice"]
        val row = positions[rowId]
        val stripe = positions["settings.stripe"]
        assertNull("settings: an in-app sign in action is drawn", positions["settings.signedout.signin"])
        assertNotNull("settings: the signed-out notice is not drawn", notice)
        assertNotNull("settings: the change password row is not drawn beside the signed-out block", row)
        assertNotNull("settings: the stripes are not drawn", stripe)
        assertTrue("settings: the row must come after the signed-out notice: $notice < $row", notice!! < row!!)
        assertTrue("settings: the row must come before the stripes: $row < $stripe", row < stripe!!)
    }
}
