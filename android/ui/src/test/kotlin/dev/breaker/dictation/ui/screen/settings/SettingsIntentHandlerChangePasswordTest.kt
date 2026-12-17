package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings handler and the change-password flag: what the host sets with showingChangePassword is
 * what the next screen draws, the flag is off until it is set, and an intent handled afterwards keeps it.
 */
class SettingsIntentHandlerChangePasswordTest {
    private val rowId = "settings.account.changepassword"

    private fun newHandler(): SettingsIntentHandler {
        val store = FakeSettingsStore(NONDEFAULT)
        return SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())
    }

    private fun Rendered.ids(): List<String> = screen.nodes.flatMap { it.flatten() }.map(Node::id)

    @Test
    fun `a handler that was never told about the row draws none`() {
        val ids = newHandler().current().ids()
        assertFalse("settings handler: the row shows before the host set anything: $ids", rowId in ids)
    }

    @Test
    fun `showing change password true makes the next screen draw the row`() {
        val handler = newHandler()
        handler.showingChangePassword(true)
        val ids = handler.current().ids()
        assertTrue("settings handler: no row after showingChangePassword(true): $ids", rowId in ids)
    }

    @Test
    fun `showing change password false takes the row away again`() {
        val handler = newHandler()
        handler.showingChangePassword(true)
        assertTrue("settings handler: control: the row must be there first", rowId in handler.current().ids())
        handler.showingChangePassword(false)
        assertFalse("settings handler: the row stayed after showingChangePassword(false)", rowId in handler.current().ids())
    }

    @Test
    fun `the flag survives an intent that is handled afterwards`() {
        val handler = newHandler()
        handler.showingChangePassword(true)
        val afterToggle = handler.handle(ScreenIntent.ToggleTheme)
        assertTrue("settings handler: the row was lost after a theme toggle: ${afterToggle.ids()}", rowId in afterToggle.ids())
    }
}
