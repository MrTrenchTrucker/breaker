package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.ValueField
import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The server address rows of the settings screen, drawn from the settings and
 * from nothing else.
 *
 * The rows are the stored list, entry 1 first, padded with blank draft rows up
 * to the count the screen holds and cut to it. The list order is the probe
 * priority, so the screen never sorts and never reorders. A draft row is an
 * empty field, not a stored address: it is drawn, and it is written only when
 * the person fills it.
 */

/**
 * The server address block: the block label, then each row in stored order with
 * its own field, its plain-http line when it is plain http and the remove and
 * move controls that can act, then, with one stored address, the line that says
 * one address must stay, then the one status line when there is a state to report,
 * and last the add control.
 *
 * [status] is the app's reading of the stored addresses as it was handed in, or
 * null when no provider was wired; the block never reads or probes anything
 * itself.
 */
internal fun serverAddressBlock(
    held: AppSettings,
    rowCount: Int,
    status: ServerAddressStatus?,
    draft: ServerDraft? = null,
): Box = Box(
    id = SettingsIds.SERVER_ROW,
    background = PaletteSlot.BACKGROUND,
    gap = Space.S,
    children = buildList<Node> {
        add(bodyLabel(SettingsIds.SERVER_LABEL, SettingsTexts.SERVER_ROW_LABEL, PaletteSlot.TEXT_MUTED))
        val rows = serverRows(held, rowCount)
        rows.forEachIndexed { index, stored ->
            add(
                ValueField(
                    id = serverRowFieldId(index),
                    text = rowText(stored),
                    muted = stored.isBlank(),
                    entryKey = serverRowKey(index),
                ),
            )
            if (ServerAddressEntry.isPlainHttp(stored)) add(plainHttpLine(index, stored))
            add(serverRowControls(index, rows.size, controlStoredCount(storedAddressCount(held), draft)))
        }
        if (storedAddressCount(held) == 1) {
            add(bodyLabel(SettingsIds.SERVER_KEEP_ONE_LINE, SettingsTexts.SERVER_ROW_KEEP_ONE, PaletteSlot.TEXT_MUTED))
        }
        serverAddressStatusLine(status, serverAddressRows(held))?.let { add(it) }
        add(
            Action(
                id = SERVER_ROW_ADD_ID,
                text = SettingsTexts.SERVER_ROW_ADD,
                enabled = rows.size < SERVER_ROW_LIMIT,
                visible = rows.last().isNotBlank(),
                intent = ScreenIntent.AddServerAddress(rows.size),
                kit = serverRowKit(ServerRowRole.ADD),
            ),
        )
    },
)

/** The roles of the server row buttons; each role has one kit, so its colour follows from the role. */
internal enum class ServerRowRole { ADD, REMOVE, MOVE }

/**
 * The button kit of a server row [role]: Add and Move are the primary raised look ([KitLook.RAISED]), and
 * Remove is the destructive one (the danger red, [KitLook.DANGER]).
 */
internal fun serverRowKit(role: ServerRowRole): KitLook = when (role) {
    ServerRowRole.ADD -> KitLook.RAISED
    ServerRowRole.REMOVE -> KitLook.DANGER
    ServerRowRole.MOVE -> KitLook.RAISED
}

/**
 * The line under the plain http row [index] for the stored address [stored]: the neutral words when
 * its host is private or a VPN address, and the warning words only when it is a public host.
 */
internal fun plainHttpLine(index: Int, stored: String): Label =
    if (ServerAddressEntry.isPrivateHost(stored)) {
        bodyLabel(serverRowPlainHttpId(index), SettingsTexts.PLAIN_HTTP_HELP, PaletteSlot.TEXT_MUTED)
    } else {
        bodyLabel(serverRowPlainHttpId(index), SettingsTexts.PLAIN_HTTP_WARNING, PaletteSlot.STATE_WARNING)
    }

/**
 * The remove, move up and move down controls of row [index] that can act. A control is drawn only when its
 * enabled state is true, and the states are the ones [serverRowActions] gives.
 */
internal fun serverRowControls(index: Int, rowCount: Int, storedCount: Int): Box = Box(
    id = "${SettingsIds.SERVER_ROW}.actions.${index + 1}",
    background = PaletteSlot.BACKGROUND,
    horizontal = true,
    gap = Space.XS,
    children = serverRowActions(index, rowCount, storedCount).filter { it.enabled },
)

/**
 * The remove, move up and move down controls of row [index], each with its enabled state. Remove is enabled when more
 * than one row is shown and the row is a draft or more than one address is stored; move up is enabled on every stored
 * row but the first, and move down on every stored row but the last. These expressions are the one rule for these
 * controls: a control is drawn exactly when it is enabled.
 */
internal fun serverRowActions(index: Int, rowCount: Int, storedCount: Int): List<Action> = listOf(
    rowAction(
        serverRowActionId(index, SettingsIds.SERVER_ACTION_REMOVE),
        SettingsTexts.SERVER_ROW_REMOVE,
        ScreenIntent.RemoveServerAddress(index),
        enabled = rowCount > 1 && (index >= storedCount || storedCount > 1),
        role = ServerRowRole.REMOVE,
    ),
    rowAction(
        serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_UP),
        SettingsTexts.SERVER_ROW_MOVE_UP,
        ScreenIntent.MoveServerAddressUp(index),
        enabled = index > 0 && index < storedCount,
        role = ServerRowRole.MOVE,
    ),
    rowAction(
        serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_DOWN),
        SettingsTexts.SERVER_ROW_MOVE_DOWN,
        ScreenIntent.MoveServerAddressDown(index),
        enabled = index + 1 < storedCount,
        role = ServerRowRole.MOVE,
    ),
)

/**
 * One server row control: its words, the row action it reports, whether it is available, and its role's kit.
 * The role decides the look, so a control keeps its look whether or not it is available.
 */
private fun rowAction(id: String, text: String, intent: ScreenIntent, enabled: Boolean, role: ServerRowRole): Action =
    Action(id = id, text = text, enabled = enabled, intent = intent, kit = serverRowKit(role))

/**
 * The words a row shows for the stored text [stored].
 *
 * Whitespace is not an address, so a blank row, a draft one or a cleared one,
 * reads the same as an empty one.
 */
private fun rowText(stored: String): String =
    if (stored.isBlank()) SettingsTexts.NOT_SET_TEXT else stored
