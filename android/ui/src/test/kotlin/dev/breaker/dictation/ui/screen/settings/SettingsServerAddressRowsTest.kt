package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.ValueField
import dev.breaker.dictation.ui.screen.flatten
import dev.breaker.dictation.ui.testing.FakeSettingsStore
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.testing.SINGLE
import dev.breaker.dictation.ui.testing.THREE_ENTRIES
import dev.breaker.dictation.ui.testing.TWO_ENTRIES
import dev.breaker.dictation.ui.theme.ThemeController
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The nodes of [s], flattened. */
private fun nodesOf(s: Screen): List<Node> = s.nodes.flatMap { it.flatten() }

/** The server address fields, in drawn order. */
private fun fieldsOf(s: Screen): List<ValueField> = nodesOf(s).filterIsInstance<ValueField>()
    .filter { it.id.startsWith(SettingsIds.SERVER_FIELD) }

/**
 * The server address rows: the stored list in order, the draft rows the add and
 * remove controls make, the four unavailable controls, and the save that writes
 * the list and its first entry together.
 *
 * A row the person adds is a draft of the screen: it is drawn and it is not
 * stored, so a draft that is never filled leaves the stored settings alone.
 */
class SettingsServerAddressRowsTest {
    private val screen = SettingsScreen()

    private fun themeOf() = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

    /** The server row controls: the add control and each row's remove and move controls. */
    private fun actionsOf(s: Screen): List<Action> = nodesOf(s).filterIsInstance<Action>()
        .filter { it.id.startsWith(SettingsIds.SERVER_ROW) }

    private fun action(s: Screen, id: String): Action =
        actionsOf(s).firstOrNull { it.id == id } ?: throw AssertionError("no action with id $id")

    /** The notice on the screen, or null when none is shown. */
    private fun Rendered.noticeText(): String? =
        screen.nodes.flatMap { it.flatten() }.firstOrNull { it.id == "settings.notice" }
            ?.let { (it as Label).text }

    /** A handler over a store holding [held], with the phone in light mode. */
    private class Fixture(held: AppSettings) {
        val store = FakeSettingsStore(held)
        val handler = SettingsIntentHandler(store, ThemeController(store, systemIsDark = false), SettingsScreen())

        /** The rows the handler draws now. */
        fun fields(): List<ValueField> = fieldsOf(handler.current().screen)
    }

    @Test
    fun `the stored rows render in stored order, entry 1 first, each with its own key`() {
        val held = THREE_ENTRIES
        val s = screen.render(held, themeOf(), null)
        assertEquals(
            listOf("settings.server.field", "settings.server.field.2", "settings.server.field.3"),
            fieldsOf(s).map { it.id },
        )
        assertEquals(
            listOf("https://a.example", "https://b.example", "https://c.example"),
            fieldsOf(s).map { it.text },
        )
        assertEquals(
            listOf("server_url", "server_address_2", "server_address_3"),
            fieldsOf(s).map { it.entryKey },
        )
        assertTrue("a stored row is not muted", fieldsOf(s).none { it.muted })
    }

    @Test
    fun `the blank install draws the one row of the blank install`() {
        val s = screen.render(SINGLE.copy(serverUrl = ""), themeOf(), null)
        assertEquals(listOf("settings.server.field"), fieldsOf(s).map { it.id })
        assertEquals("(not set)", fieldsOf(s).single().text)
        assertTrue("the blank row is muted", fieldsOf(s).single().muted)
        assertEquals("server_url", fieldsOf(s).single().entryKey)
    }

    @Test
    fun `add appends a draft row, caps at three, and a draft row is not stored`() {
        val f = Fixture(SINGLE)
        assertEquals(1, f.fields().size)
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        assertEquals(2, f.fields().size)
        assertEquals("(not set)", f.fields()[1].text)
        assertTrue("a draft row is muted", f.fields()[1].muted)
        assertEquals("a draft row is not stored", 0, f.store.saveAttempts)
        assertEquals(SINGLE, f.store.current)
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[1], "https://b.example"))
        f.handler.handle(ScreenIntent.AddServerAddress(2))
        assertEquals(3, f.fields().size)
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[2], "https://c.example"))
        f.handler.handle(ScreenIntent.AddServerAddress(3))
        assertEquals("three rows is the most the screen offers", 3, f.fields().size)
    }

    @Test
    fun `remove takes a row away, keeps one row at the least, and stores the rows that are left`() {
        // Re-pointed: Remove stores the rows that are left, so a removed row does not come back on the next add.
        val f = Fixture(TWO_ENTRIES)
        assertEquals(2, f.fields().size)
        f.handler.handle(ScreenIntent.RemoveServerAddress(1))
        assertEquals(1, f.fields().size)
        assertEquals("https://a.example", f.fields().single().text)
        assertEquals("the removed row is stored away", "https://a.example", f.store.current.serverUrl)
        f.handler.handle(ScreenIntent.RemoveServerAddress(0))
        assertEquals("one row is the least the screen keeps", 1, f.fields().size)
        assertEquals("a lone row is not removed from the store", "https://a.example", f.store.current.serverUrl)
    }

    @Test
    fun `the four controls are disabled exactly where the screen cannot act`() {
        val one = Fixture(SINGLE)
        val oneRow = one.handler.current().screen
        assertTrue("add is available while fewer than three rows show", action(oneRow, SERVER_ROW_ADD_ID).enabled)
        assertFalse("remove is unavailable while one row remains", action(oneRow, "settings.server.remove.1").enabled)
        assertFalse("move up is unavailable on row 1", action(oneRow, "settings.server.up.1").enabled)
        assertFalse("move down is unavailable on the last row", action(oneRow, "settings.server.down.1").enabled)

        val three = Fixture(THREE_ENTRIES)
        val threeRows = three.handler.current().screen
        assertFalse("add is unavailable at three rows", action(threeRows, SERVER_ROW_ADD_ID).enabled)
        assertTrue(action(threeRows, "settings.server.remove.1").enabled)
        assertTrue(action(threeRows, "settings.server.remove.3").enabled)
        assertFalse("move up is unavailable on row 1", action(threeRows, "settings.server.up.1").enabled)
        assertTrue(action(threeRows, "settings.server.up.2").enabled)
        assertTrue(action(threeRows, "settings.server.down.2").enabled)
        assertFalse("move down is unavailable on the last row", action(threeRows, "settings.server.down.3").enabled)
    }

    @Test
    fun `each row control carries the row action and the words held for it`() {
        val s = screen.render(SINGLE, themeOf(), null)
        assertEquals(ScreenIntent.AddServerAddress(1), action(s, SERVER_ROW_ADD_ID).intent)
        assertEquals(ScreenIntent.RemoveServerAddress(0), action(s, "settings.server.remove.1").intent)
        assertEquals(ScreenIntent.MoveServerAddressUp(0), action(s, "settings.server.up.1").intent)
        assertEquals(ScreenIntent.MoveServerAddressDown(0), action(s, "settings.server.down.1").intent)
        assertEquals(SettingsTexts.SERVER_ROW_ADD, action(s, SERVER_ROW_ADD_ID).text)
        assertEquals(SettingsTexts.SERVER_ROW_REMOVE, action(s, "settings.server.remove.1").text)
        assertEquals(SettingsTexts.SERVER_ROW_MOVE_UP, action(s, "settings.server.up.1").text)
        assertEquals(SettingsTexts.SERVER_ROW_MOVE_DOWN, action(s, "settings.server.down.1").text)
    }

    @Test
    fun `move up and down reorder the stored rows and keep the list order as probe priority`() {
        val held = THREE_ENTRIES
        val f = Fixture(held)
        f.handler.handle(ScreenIntent.MoveServerAddressDown(0))
        assertEquals(
            listOf("https://b.example", "https://a.example", "https://c.example"),
            f.fields().map { it.text },
        )
        f.handler.handle(ScreenIntent.MoveServerAddressUp(1))
        assertEquals(
            listOf("https://a.example", "https://b.example", "https://c.example"),
            f.fields().map { it.text },
        )
        assertEquals("each move is stored once", 2, f.store.saveAttempts)
        assertEquals(
            listOf("https://a.example", "https://b.example", "https://c.example"),
            f.store.current.serverAddresses,
        )
        assertEquals("https://a.example", f.store.current.serverUrl)
    }

    @Test
    fun `a row the rule refuses is not saved and the stored rows stay`() {
        val held = TWO_ENTRIES
        val f = Fixture(held)
        val after = f.handler.handle(ScreenIntent.SetSetting("server_address_2", "ftp://box.example"))
        assertEquals("a refused row saves nothing", 0, f.store.saveAttempts)
        assertEquals("That server address cannot be used. Nothing was changed.", after.noticeText())
        assertEquals(listOf("https://a.example", "https://b.example"), f.fields().map { it.text })
        assertEquals(held, f.store.current)
    }

    @Test
    fun `a list the rule refuses whole is not saved`() {
        val held = TWO_ENTRIES
        val f = Fixture(held)
        val after = f.handler.handle(ScreenIntent.SetSetting("server_address_2", "https://a.example"))
        assertEquals("a duplicate entry refuses the whole list", 0, f.store.saveAttempts)
        assertEquals("That server address cannot be used. Nothing was changed.", after.noticeText())
        assertEquals(held, f.store.current)
    }

    @Test
    fun `a blank row in the middle is removed before the rule runs, so the list saves two entries in order`() {
        val f = Fixture(THREE_ENTRIES)
        val after = f.handler.handle(ScreenIntent.SetSetting("server_address_2", ""))
        assertEquals("clearing a row saves once", 1, f.store.saveAttempts)
        assertEquals(
            "the blank is not stored and the survivors keep their order",
            listOf("https://a.example", "https://c.example"),
            f.store.current.serverAddresses,
        )
        assertEquals("https://a.example", f.store.current.serverUrl)
        assertEquals("a refused edit would have noticed; this one did not", null, after.noticeText())
    }

    @Test
    fun `clearing row 1 of two promotes the second to entry 1 instead of refusing`() {
        val f = Fixture(TWO_ENTRIES)
        val after = f.handler.handle(ScreenIntent.SetSetting("server_url", ""))
        assertEquals(1, f.store.saveAttempts)
        assertEquals(
            "the second entry is now entry 1, and a one-entry list is serverUrl alone",
            emptyList<String>(),
            f.store.current.serverAddresses,
        )
        assertEquals("https://b.example", f.store.current.serverUrl)
        assertEquals(null, after.noticeText())
    }

    @Test
    fun `clearing the only stored row clears the address`() {
        val f = Fixture(SINGLE)
        val after = f.handler.handle(ScreenIntent.SetSetting("server_url", ""))
        assertEquals(1, f.store.saveAttempts)
        assertEquals("", f.store.current.serverUrl)
        assertEquals(emptyList<String>(), f.store.current.serverAddresses)
        assertEquals(null, after.noticeText())
    }

    @Test
    fun `a typed row beyond the stored count lands at the end of the list`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.SetSetting("server_address_3", "https://c.example"))
        assertEquals(
            listOf("https://srv.example.invalid:8443", "https://c.example"),
            f.store.current.serverAddresses,
        )
        assertEquals("https://srv.example.invalid:8443", f.store.current.serverUrl)
    }

    @Test
    fun `a plain http row on a public host carries the warning line`() {
        val held = TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "http://b.example"))
        val s = screen.render(held, themeOf(), null)
        val lines = nodesOf(s).filter { it.id.startsWith(SettingsIds.PLAIN_HTTP_LINE) }
        assertEquals(listOf("settings.server.plainHttp.2"), lines.map { it.id })
        assertEquals(SettingsTexts.PLAIN_HTTP_WARNING, (lines.single() as Label).text)
    }

    @Test
    fun `a plain http row on a private or VPN host carries the neutral help line`() {
        val held = TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "http://10.0.0.5:18300"))
        val s = screen.render(held, themeOf(), null)
        val lines = nodesOf(s).filter { it.id.startsWith(SettingsIds.PLAIN_HTTP_LINE) }
        assertEquals(listOf("settings.server.plainHttp.2"), lines.map { it.id })
        assertEquals(SettingsTexts.PLAIN_HTTP_HELP, (lines.single() as Label).text)
    }

    @Test
    fun `the save writes the list and its first entry together`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.SetSetting("server_url", "https://box.example"))
        assertEquals(
            SINGLE.copy(serverUrl = "https://box.example"),
            f.store.current,
        )
        assertEquals(1, f.store.saveAttempts)
    }

    @Test
    fun `editing the only stored address yields the canonical single form, not a one-entry list`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.SetSetting("server_url", "https://box.example"))
        assertEquals(
            "the list stays empty while there is only one address",
            emptyList<String>(),
            f.store.current.serverAddresses,
        )
        assertEquals("https://box.example", f.store.current.serverUrl)
        assertEquals(
            "and the stored settings equal the same address held the legacy way",
            SINGLE.copy(serverUrl = "https://box.example"),
            f.store.current,
        )
    }

    @Test
    fun `a draft row that is filled becomes a stored row`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        f.handler.handle(ScreenIntent.SetSetting("server_address_2", "https://b.example"))
        assertEquals(
            listOf("https://srv.example.invalid:8443", "https://b.example"),
            f.store.current.serverAddresses,
        )
        assertEquals("https://srv.example.invalid:8443", f.store.current.serverUrl)
        assertEquals("only the fill is stored, not the add", 1, f.store.saveAttempts)
    }

    @Test
    fun `add is refused while the last row is blank, so a blank install never gains a second blank row`() {
        val blank = SINGLE.copy(serverUrl = "", serverAddresses = emptyList())
        val f = Fixture(blank)
        assertEquals(1, f.fields().size)
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        assertEquals("no second blank row while the first is blank", 1, f.fields().size)
        assertEquals("a refused add is not stored", 0, f.store.saveAttempts)
    }

    @Test
    fun `a press on Add with typed text the rule refuses shows the address notice`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.AddServerAddress(1, "not a url"))
        assertEquals("nothing is saved for a refused text", 0, f.store.saveAttempts)
        val refusedAddress = Fixture(SINGLE)
        refusedAddress.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[0], "not a url"))
        assertEquals("the refused Add shows the notice a refused address shows", refusedAddress.handler.current().noticeText(), f.handler.current().noticeText())
    }

    @Test
    fun `an edit in row 1 survives a press on Remove in row 2`() {
        // The view commits the focused entry before a press (beforePress), through the same SetSetting as Done.
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "http://b.example")))
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[0], "https://z.example"))
        f.handler.handle(ScreenIntent.RemoveServerAddress(1))
        assertEquals("the edit in row 1 is kept", "https://z.example", f.fields()[0].text)
        assertEquals("row 2 is the one removed", 1, f.fields().size)
    }

    @Test
    fun `remove of row 1 with an uncommitted row 2 leaves that row's text, and the next add draws an empty row`() {
        // The device sequence: row 1 saved, Add, text typed in row 2 and not pressed through. The view commits the
        // focused row first (beforePress), then Remove on row 1 is pressed.
        val f = Fixture(SINGLE.copy(serverUrl = "https://a.example", serverAddresses = emptyList()))
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[1], "https://b.example"))
        f.handler.handle(ScreenIntent.RemoveServerAddress(0))
        assertEquals("the removed row is gone and row 2 is the one kept", listOf("https://b.example"), f.fields().map { it.text })
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        val blankDraft = Fixture(SINGLE.copy(serverUrl = "", serverAddresses = emptyList())).fields().single()
        assertEquals("the kept row is B", "https://b.example", f.fields()[0].text)
        assertEquals("the next add draws an empty row, with no text carried over", blankDraft.text, f.fields()[1].text)
    }

    @Test
    fun `remove of the middle row with an uncommitted row 3 keeps that row's text`() {
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "https://b.example")))
        f.handler.handle(ScreenIntent.AddServerAddress(2))
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[2], "https://c.example"))
        f.handler.handle(ScreenIntent.RemoveServerAddress(1))
        assertEquals(listOf("https://a.example", "https://c.example"), f.fields().map { it.text })
    }

    @Test
    fun `move up with an uncommitted row 3 keeps that row's text in place`() {
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "https://b.example")))
        f.handler.handle(ScreenIntent.AddServerAddress(2))
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[2], "https://c.example"))
        f.handler.handle(ScreenIntent.MoveServerAddressUp(2))
        assertEquals(listOf("https://a.example", "https://c.example", "https://b.example"), f.fields().map { it.text })
    }

    @Test
    fun `move down with an uncommitted row 3 keeps that row's text in place`() {
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "https://b.example")))
        f.handler.handle(ScreenIntent.AddServerAddress(2))
        f.handler.handle(ScreenIntent.SetSetting(SERVER_ROW_KEYS[2], "https://c.example"))
        f.handler.handle(ScreenIntent.MoveServerAddressDown(0))
        assertEquals(listOf("https://b.example", "https://a.example", "https://c.example"), f.fields().map { it.text })
    }

    @Test
    fun `remove and move stay disabled on a one-row install by design, with their labels in place`() {
        val one = screen.render(SINGLE, themeOf(), null)
        val remove = action(one, "settings.server.remove.1")
        val down = action(one, "settings.server.down.1")
        assertFalse("remove is disabled by design on one row", remove.enabled)
        assertFalse("move down is disabled by design on the last row", down.enabled)
        assertEquals("the label stays on the control", SettingsTexts.SERVER_ROW_REMOVE, remove.text)
        // Each role has its own kit (Remove is the destructive red, Move the raised look), so the two
        // designed-disabled controls do not share one kit: the role sets the colour, and a disabled state only fades it.
        assertEquals("the disabled remove keeps the danger look", KitLook.DANGER, remove.kit)
        assertEquals("the disabled move down keeps the raised look", KitLook.RAISED, down.kit)
        assertEquals("the designed-disabled controls share one emphasis", down.emphasis, remove.emphasis)
    }

    @Test
    fun `add is hidden while the last drawn row is blank`() {
        val blank = SINGLE.copy(serverUrl = "", serverAddresses = emptyList())
        val s = screen.render(blank, themeOf(), null)
        assertFalse("add is hidden over a blank last row", action(s, SERVER_ROW_ADD_ID).visible)
    }

    @Test
    fun `a second add over a blank draft row adds nothing`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        assertEquals(2, f.fields().size)
        assertTrue("the new row is a muted blank draft", fieldsOf(f.handler.current().screen)[1].muted)
        f.handler.handle(ScreenIntent.AddServerAddress(2))
        assertEquals("a second add over the blank draft is refused", 2, f.fields().size)
        assertEquals("a refused add is not stored", 0, f.store.saveAttempts)
    }

    @Test
    fun `a press on Add with typed text saves it as Enter does and adds no row on a blank install`() {
        val f = Fixture(SINGLE.copy(serverUrl = "", serverAddresses = emptyList()))
        f.handler.handle(ScreenIntent.AddServerAddress(1, "https://a.example"))
        assertEquals("the typed text is the stored address", "https://a.example", f.fields()[0].text)
        assertEquals("the press acts like Enter: no second row", 1, f.fields().size)
    }

    @Test
    fun `a press on Add with typed text in an earlier row saves that row and keeps the row count`() {
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "http://b.example")))
        f.handler.handle(ScreenIntent.AddServerAddress(2, "https://z.example", typedRow = 0))
        assertEquals("the typed text is saved into the row it is typed in", "https://z.example", f.fields()[0].text)
        assertEquals("the second row is kept", "http://b.example", f.fields()[1].text)
        assertEquals("the row count is kept", 2, f.fields().size)
    }

    @Test
    fun `a press on Add with typed text saves it into the last row and keeps the row count`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.AddServerAddress(1, "https://c.example"))
        assertEquals("https://c.example", f.fields()[0].text)
        assertEquals("the row count is kept", 1, f.fields().size)
    }

    @Test
    fun `a press on Add with typed text the rule refuses saves nothing`() {
        val f = Fixture(SINGLE)
        f.handler.handle(ScreenIntent.AddServerAddress(1, "not a url"))
        assertEquals("nothing is saved for a refused text", 0, f.store.saveAttempts)
        assertEquals(SINGLE, f.store.current)
    }

    @Test
    fun `a save from focus loss goes through the same row save as Done`() {
        val f = Fixture(SINGLE.copy(serverUrl = "", serverAddresses = emptyList()))
        f.handler.handle(ScreenIntent.SetSetting(serverRowKey(0)!!, "https://a.example"))
        assertEquals("https://a.example", f.fields()[0].text)
    }

    @Test
    fun `remove on the only stored address with a blank draft drawn changes nothing and looks disabled`() {
        val f = Fixture(SINGLE.copy(serverUrl = "https://a.example", serverAddresses = emptyList()))
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        assertEquals("the screen draws the stored row and the draft row", 2, f.fields().size)
        assertFalse(
            "remove on the stored row is disabled",
            action(f.handler.current().screen, serverRowActionId(0, SettingsIds.SERVER_ACTION_REMOVE)).enabled,
        )
        f.handler.handle(ScreenIntent.RemoveServerAddress(0))
        assertEquals("the stored address is kept", listOf("https://a.example"), f.store.current.serverAddressList())
        assertEquals("the screen draws the stored row and the draft row", 2, f.fields().size)
    }

    @Test
    fun `remove on a blank draft row only un-draws it`() {
        val f = Fixture(SINGLE.copy(serverUrl = "https://a.example", serverAddresses = emptyList()))
        f.handler.handle(ScreenIntent.AddServerAddress(1))
        f.handler.handle(ScreenIntent.RemoveServerAddress(1))
        assertEquals("the draft row is un-drawn", 1, f.fields().size)
        assertEquals("the stored address is kept", listOf("https://a.example"), f.store.current.serverAddressList())
    }

    @Test
    fun `remove on a stored row stays allowed while another stored address stays`() {
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "https://b.example")))
        f.handler.handle(ScreenIntent.RemoveServerAddress(0))
        assertEquals(listOf("https://b.example"), f.store.current.serverAddressList())
    }

    @Test
    fun `move down on the last stored row is disabled while a blank draft row is drawn`() {
        val f = Fixture(TWO_ENTRIES.copy(serverAddresses = listOf("https://a.example", "https://b.example")))
        f.handler.handle(ScreenIntent.AddServerAddress(2))
        assertFalse(
            "move down on the last stored row is disabled",
            action(f.handler.current().screen, serverRowActionId(1, SettingsIds.SERVER_ACTION_MOVE_DOWN)).enabled,
        )
    }

    @Test
    fun `row 1 remove is enabled while row 2 holds typed text that a press would save, and disabled while row 2 is blank`() {
        val held = SINGLE.copy(serverUrl = "https://a.example", serverAddresses = emptyList())
        val typed = serverAddressBlock(held, 2, null, ServerDraft(1, "https://b.example"))
        assertTrue(
            "remove on row 1 is enabled while row 2 holds typed text the press would save",
            blockAction(typed, "settings.server.remove.1").enabled,
        )
        val blank = serverAddressBlock(held, 2, null, ServerDraft(1, ""))
        assertFalse(
            "remove on row 1 is disabled while row 2 is blank",
            blockAction(blank, "settings.server.remove.1").enabled,
        )
    }

    /** The action of the server block [block] with the id [id]. */
    private fun blockAction(block: Box, id: String): Action =
        block.flatten().filterIsInstance<Action>().firstOrNull { it.id == id } ?: throw AssertionError("no action with id $id")
}
