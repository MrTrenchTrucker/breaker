package dev.breaker.dictation.ui.render

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.ValueField
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.screen.settings.SERVER_ROW_KEYS
import dev.breaker.dictation.ui.screen.settings.ServerDraft
import dev.breaker.dictation.ui.screen.settings.SettingsIds
import dev.breaker.dictation.ui.screen.settings.SettingsIntentHandler
import dev.breaker.dictation.ui.screen.settings.SettingsScreen
import dev.breaker.dictation.ui.screen.settings.serverAddressBlock
import dev.breaker.dictation.ui.screen.settings.serverRowActionId
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.SINGLE
import dev.breaker.dictation.ui.testing.TWO_ENTRIES
import dev.breaker.dictation.ui.theme.ThemeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings screen, a fake view and the commit, wired the way the host wires them, run on the JVM. The screen is the real
 * handler and reducer; the view is reduced to its text entries, their typed text and their drawn rows. Views are rebuilt on
 * every change, so the typed text is held only until the next rebuild and is carried back from there.
 */
private class Harness(start: AppSettings) {
    private val store = FakeSettingsStore(start)
    private val handler = SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())

    /** The typed text of each entry as its view holds it. */
    private val held = LinkedHashMap<String, String>()
    private var focusKey: String? = null

    private val commit = PressCommit(object : PressPort {
        override fun focused(): FocusedText? =
            focusKey?.takeIf { held.containsKey(it) }?.let { FocusedText(it, held.getValue(it), storedText(it)) }

        override fun unsaved(): List<FocusedText> =
            held.filter { (key, text) -> hasRow(key) && text != storedText(key) }
                .map { (key, text) -> FocusedText(key, text, storedText(key)) }

        override fun storedText(key: String): String =
            rows().firstOrNull { it.entryKey == key }?.let { if (it.muted) "" else it.text } ?: ""

        override fun send(intent: ScreenIntent) = rebuild(intent)

        override fun putBack(key: String, text: String, focus: Boolean) {
            if (!hasRow(key)) return
            held[key] = text
            if (focus) focusKey = key
        }
    })

    private fun hasRow(key: String): Boolean = rows().any { it.entryKey == key }

    private fun rows(): List<ValueField> = handler.current().screen.nodes.flatMap { it.flatten() }
        .filterIsInstance<ValueField>()
        .filter { it.entryKey in SERVER_ROW_KEYS }

    /** The text each drawn row shows: its typed text when it has one, else what the screen stores; a blank row shows nothing. */
    fun shown(): List<String> = rows().map { field -> held[field.entryKey] ?: if (field.muted) "" else field.text }

    /** The stored addresses of the settings store. */
    fun stored(): List<String> = store.current.serverAddressList()

    /** The focused entry and its typed text, or null. */
    fun typed(): Pair<String, String>? = focusKey?.let { key -> held[key]?.let { key to it } }

    /** The user types in the entry of [key], which takes the focus. */
    fun type(key: String, text: String) {
        held[key] = text
        focusKey = key
    }

    /** The focus leaves the entry without a commit, and the typed text stays in the entry. */
    fun leaveFocus() {
        focusKey = null
    }

    /** The focus leaves and the typed text is gone. */
    fun blur() {
        held.clear()
        focusKey = null
    }

    /** A press as the host runs it: the commit first, then the press when the commit did not refuse it. */
    fun press(intent: ScreenIntent) {
        if (commit.beforePress(intent)) rebuild(intent)
    }

    /** A change the screen makes without a press. */
    fun external(intent: ScreenIntent) = rebuild(intent)

    /**
     * A Remove as the look allows it: the Remove of the row is drawn for the focused typed text, and the press is made only
     * when that Remove is drawn enabled. Returns true when the press is made.
     */
    fun pressIfEnabled(intent: ScreenIntent.RemoveServerAddress): Boolean {
        val draft = typed()?.let { (key, text) -> ServerDraft(SERVER_ROW_KEYS.indexOf(key), text) }
        val block = serverAddressBlock(store.current, rows().size, null, draft)
        val remove = serverRowActionId(intent.index, SettingsIds.SERVER_ACTION_REMOVE)
        val enabled = block.flatten().filterIsInstance<Action>().firstOrNull { it.id == remove }?.enabled == true
        if (enabled) press(intent)
        return enabled
    }

    /** The host's rebuild around one intent: the carry before, the new views with no typed text, the carry after. */
    private fun rebuild(intent: ScreenIntent) {
        commit.beforeRebuild()
        held.clear()
        focusKey = null
        handler.handle(intent)
        commit.afterRebuild()
    }
}

class PressCommitBehaviourTest {
    private val a = "https://a.example"
    private val b = "https://b.example"
    private val c = "https://c.example"
    private val a2 = "https://a2.example"
    private val b2 = "https://b2.example"
    private val c2 = "https://c2.example"

    private fun three(): Harness = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b, c)))

    @Test
    fun `the device sequence row 1 saved row 2 typed and not saved Remove on row 1 leaves B then Add draws an empty row`() {
        val h = Harness(SINGLE.copy(serverUrl = a, serverAddresses = emptyList()))
        h.press(ScreenIntent.AddServerAddress(1))
        h.type(SERVER_ROW_KEYS[1], b)
        h.press(ScreenIntent.RemoveServerAddress(0))
        assertEquals("the removed row is gone and the typed row is kept", listOf(b), h.shown())
        h.press(ScreenIntent.AddServerAddress(1))
        assertEquals("the next add draws an empty row, with no text carried over", listOf(b, ""), h.shown())
    }

    @Test
    fun `a refused save stops the press and keeps the typed text where it is`() {
        val h = Harness(SINGLE.copy(serverUrl = a, serverAddresses = emptyList()))
        h.press(ScreenIntent.AddServerAddress(1))
        h.type(SERVER_ROW_KEYS[1], "not a url")
        h.press(ScreenIntent.RemoveServerAddress(0))
        assertEquals("the press did not go on, and the text stays", listOf(a, "not a url"), h.shown())
    }

    @Test
    fun `a carried text goes back only to the row it came from`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b, c)))
        h.type(SERVER_ROW_KEYS[1], b2)
        h.external(ScreenIntent.RemoveServerAddress(0))
        assertEquals("row 2 holds C, so the text typed for B does not land on it", listOf(b, c), h.shown())
        assertNull("the carried text is dropped, not moved", h.typed())
    }

    @Test
    fun `a carried text is put back once and a later rebuild does not bring it back`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.type(SERVER_ROW_KEYS[0], a2)
        h.external(ScreenIntent.SetSetting("unknown.key", "x"))
        assertEquals("the typed text is back in its row", listOf(a2, b), h.shown())
        h.blur()
        h.external(ScreenIntent.SetSetting("unknown.key", "x"))
        assertNull("the carried text is not brought back after the focus left", h.typed())
        assertEquals(listOf(a, b), h.shown())
    }

    @Test
    fun `a move up with an uncommitted row 3 keeps that row's text`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.press(ScreenIntent.AddServerAddress(2))
        h.type(SERVER_ROW_KEYS[2], c)
        h.press(ScreenIntent.MoveServerAddressUp(1))
        assertEquals(listOf(b, a, c), h.shown())
    }

    @Test
    fun `a move down with an uncommitted row 3 keeps that row's text`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.press(ScreenIntent.AddServerAddress(2))
        h.type(SERVER_ROW_KEYS[2], c)
        h.press(ScreenIntent.MoveServerAddressDown(0))
        assertEquals(listOf(b, a, c), h.shown())
    }

    @Test
    fun `a refused typed Add keeps the typed text on screen`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.press(ScreenIntent.AddServerAddress(2))
        h.type(SERVER_ROW_KEYS[2], "not a url")
        h.press(ScreenIntent.AddServerAddress(3, "not a url", typedRow = 2))
        assertEquals("the refused text stays in its row", listOf(a, b, "not a url"), h.shown())
    }

    @Test
    fun `text typed in the last row, not focused, survives a Remove of the middle row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[2], c2)
        h.leaveFocus()
        h.press(ScreenIntent.RemoveServerAddress(1))
        assertEquals("the text stays with its row, at row 2", listOf(a, c2), h.shown())
    }

    @Test
    fun `refused text in the last row, not focused, survives a Remove of the middle row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[2], "not a url")
        h.leaveFocus()
        h.press(ScreenIntent.RemoveServerAddress(1))
        assertEquals("the refused text stays with its row", listOf(a, "not a url"), h.shown())
    }

    @Test
    fun `text typed in the second row survives a Remove of the first row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[1], b2)
        h.leaveFocus()
        h.press(ScreenIntent.RemoveServerAddress(0))
        assertEquals("the text stays with its row, at row 1", listOf(b2, c), h.shown())
    }

    @Test
    fun `text typed in the row being removed may drop, and no row draws it`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[1], b2)
        h.leaveFocus()
        h.press(ScreenIntent.RemoveServerAddress(1))
        assertEquals(listOf(a, c), h.shown())
        assertFalse("the removed row's text is not drawn", h.shown().contains(b2))
    }

    @Test
    fun `text typed in the row before the last survives a Remove of the last row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[1], b2)
        h.leaveFocus()
        h.press(ScreenIntent.RemoveServerAddress(2))
        assertEquals(listOf(a, b2), h.shown())
    }

    @Test
    fun `a Move up of the row with the edit moves the edit with that row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[1], b2)
        h.leaveFocus()
        h.press(ScreenIntent.MoveServerAddressUp(1))
        assertEquals("the edit stays in its row, at row 1", listOf(b2, a, c), h.shown())
    }

    @Test
    fun `a Move up with an edit in another row keeps that edit in its row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[2], c2)
        h.leaveFocus()
        h.press(ScreenIntent.MoveServerAddressUp(1))
        assertEquals(listOf(b, a, c2), h.shown())
    }

    @Test
    fun `a Move down with an edit in another row keeps that edit in its row`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[0], a2)
        h.leaveFocus()
        h.press(ScreenIntent.MoveServerAddressDown(1))
        assertEquals(listOf(a2, c, b), h.shown())
    }

    @Test
    fun `typed text in the last stored row survives a Move down that the store refuses, with a blank draft drawn`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.press(ScreenIntent.AddServerAddress(2))
        h.type(SERVER_ROW_KEYS[1], b2)
        h.leaveFocus()
        h.press(ScreenIntent.MoveServerAddressDown(1))
        assertEquals("the store did not move the row, so the text stays in its row", listOf(a, b2, ""), h.shown())
    }

    @Test
    fun `a refused text blocks a Remove, and a clearing that deletes a row above the target stops the press before any Remove`() {
        val h = three()
        h.type(SERVER_ROW_KEYS[0], "not a url")
        h.press(ScreenIntent.RemoveServerAddress(2))
        assertEquals("the refused text blocks the Remove", listOf(a, b, c), h.stored())
        h.type(SERVER_ROW_KEYS[0], "")
        h.press(ScreenIntent.RemoveServerAddress(1))
        assertEquals("the clearing deletes the first address, and no Remove runs after it", listOf(b, c), h.stored())
        assertEquals("the screen shows the rows as they stand after the clearing", listOf(b, c), h.shown())
        h.press(ScreenIntent.RemoveServerAddress(0))
        assertEquals("a second press removes b, the row the screen shows at index 0", listOf(c), h.stored())
    }

    @Test
    fun `a typed draft saved as a new stored row lets a Remove pressed with it run in the same press`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.press(ScreenIntent.AddServerAddress(2))
        h.type(SERVER_ROW_KEYS[2], c)
        h.press(ScreenIntent.RemoveServerAddress(0))
        assertEquals("the save adds row 3, and the Remove of row 1 runs in the same press", listOf(b, c), h.stored())
        assertEquals("the screen shows the rows after the Remove", listOf(b, c), h.shown())
    }

    @Test
    fun `the device sequence through the enabled flag, row 1 saved and row 2 typed, Remove on row 1 is pressed and removes A in one press`() {
        val h = Harness(SINGLE.copy(serverUrl = a, serverAddresses = emptyList()))
        h.press(ScreenIntent.AddServerAddress(1))
        h.type(SERVER_ROW_KEYS[1], b)
        assertTrue("the look says Remove on row 1 is enabled, so the press is made", h.pressIfEnabled(ScreenIntent.RemoveServerAddress(0)))
        assertEquals("row 1 is removed in the same press and B is kept", listOf(b), h.shown())
        assertEquals("the stored list holds B only", listOf(b), h.stored())
    }

    @Test
    fun `the Remove on row 1 is not pressed while row 2 is blank, and A stays`() {
        val h = Harness(SINGLE.copy(serverUrl = a, serverAddresses = emptyList()))
        h.press(ScreenIntent.AddServerAddress(1))
        h.type(SERVER_ROW_KEYS[1], "")
        assertFalse("the look draws no Remove on row 1, so no press is made", h.pressIfEnabled(ScreenIntent.RemoveServerAddress(0)))
        assertEquals("the stored list holds A only", listOf(a), h.stored())
    }

    @Test
    fun `Add with focus in an unchanged saved row appends a blank row and keeps the saved value`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.type(SERVER_ROW_KEYS[0], a)
        h.press(ScreenIntent.AddServerAddress(2, a, typedRow = 0))
        assertEquals("the new blank row is drawn and the saved row keeps its value", listOf(a, b, ""), h.shown())
        assertEquals("nothing new is stored", listOf(a, b), h.stored())
    }

    @Test
    fun `Add with focus in a changed saved row saves that text and adds no row in the same press`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.type(SERVER_ROW_KEYS[0], a2)
        h.press(ScreenIntent.AddServerAddress(2, a2, typedRow = 0))
        assertEquals("the changed row is saved and no blank row is drawn", listOf(a2, b), h.shown())
        assertEquals("the stored list holds the saved text", listOf(a2, b), h.stored())
    }

    @Test
    fun `Add with a trailing space on an unchanged saved row appends a blank row and keeps the saved value`() {
        val h = Harness(TWO_ENTRIES.copy(serverAddresses = listOf(a, b)))
        h.type(SERVER_ROW_KEYS[0], "$a ")
        h.press(ScreenIntent.AddServerAddress(2, "$a ", typedRow = 0))
        assertEquals("the padded text of the unchanged row is drawn with a blank row after it", listOf("$a ", b, ""), h.shown())
        assertEquals("nothing new is stored", listOf(a, b), h.stored())
    }
}
