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
 * The settings handler and the devices flag: what the host sets with showingDevices is what the next screen
 * draws, the row is off until the host sets it, and the flag is kept through an intent handled afterwards.
 */
class SettingsIntentHandlerDevicesTest {

    private val rowId = "settings.account.devices"

    private fun newHandler(): SettingsIntentHandler {
        val store = FakeSettingsStore(NONDEFAULT)
        return SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())
    }

    private fun Rendered.ids(): List<String> = screen.nodes.flatMap { it.flatten() }.map(Node::id)

    @Test
    fun `a handler that was never told about the devices row draws none`() {
        val ids = newHandler().current().ids()
        assertFalse("settings handler: the devices row shows before the host set anything: $ids", rowId in ids)
    }

    @Test
    fun `showing devices true makes the next screen draw the row`() {
        val handler = newHandler()
        handler.showingDevices(true)
        val ids = handler.current().ids()
        assertTrue("settings handler: no devices row after showingDevices(true): $ids", rowId in ids)
    }

    @Test
    fun `showing devices false takes the row away again`() {
        val handler = newHandler()
        handler.showingDevices(true)
        assertTrue("settings handler: control: the devices row must be there first", rowId in handler.current().ids())
        handler.showingDevices(false)
        assertFalse("settings handler: the devices row stayed after showingDevices(false)", rowId in handler.current().ids())
    }

    @Test
    fun `the devices flag survives an intent that is handled afterwards`() {
        val handler = newHandler()
        handler.showingDevices(true)
        val afterToggle = handler.handle(ScreenIntent.ToggleTheme)
        assertTrue("settings handler: the devices row was lost after a theme toggle: ${afterToggle.ids()}", rowId in afterToggle.ids())
    }
}
