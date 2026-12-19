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
 * its own field, its plain-http line when it is plain http and its remove and
 * move controls, then the one status line when there is a state to report, and
 * last the add control.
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
            if (ServerAddressEntry.isPlainHttp(stored)) {
                add(
                    bodyLabel(
                        serverRowPlainHttpId(index),
                        SettingsTexts.PLAIN_HTTP_HELP,
                        PaletteSlot.TEXT_MUTED,
                    ),
                )
            }
            add(serverRowControls(index, rows.size, controlStoredCount(storedAddressCount(held), draft)))
        }
        serverAddressStatusLine(status, serverAddressRows(held))?.let { add(it) }
        add(
            Action(
                id = SERVER_ROW_ADD_ID,
                text = SettingsTexts.SERVER_ROW_ADD,
                enabled = rows.size < SERVER_ROW_LIMIT,
                visible = rows.last().isNotBlank(),
                intent = ScreenIntent.AddServerAddress(rows.size),
                kit = KitLook.RAISED,
            ),
        )
    },
)

/**
 * The remove and move controls of row [index]: remove is unavailable while one
 * row remains, move up on row 1, and move down on the last row.
 */
internal fun serverRowControls(index: Int, rowCount: Int, storedCount: Int): Box = Box(
    id = "${SettingsIds.SERVER_ROW}.actions.${index + 1}",
    background = PaletteSlot.BACKGROUND,
    horizontal = true,
    gap = Space.XS,
    children = listOf(
        rowAction(
            serverRowActionId(index, SettingsIds.SERVER_ACTION_REMOVE),
            SettingsTexts.SERVER_ROW_REMOVE,
            ScreenIntent.RemoveServerAddress(index),
            enabled = rowCount > 1 && (index >= storedCount || storedCount > 1),
            kit = KitLook.DANGER,
        ),
        rowAction(
            serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_UP),
            SettingsTexts.SERVER_ROW_MOVE_UP,
            ScreenIntent.MoveServerAddressUp(index),
            enabled = index > 0 && index < storedCount,
            kit = KitLook.RAISED,
        ),
        rowAction(
            serverRowActionId(index, SettingsIds.SERVER_ACTION_MOVE_DOWN),
            SettingsTexts.SERVER_ROW_MOVE_DOWN,
            ScreenIntent.MoveServerAddressDown(index),
            enabled = index + 1 < storedCount,
            kit = KitLook.RAISED,
        ),
    ),
)

/**
 * One server row control: its words, the row action it reports, whether it is available, and the kit look it is
 * drawn with. The look is chosen by the caller, so a control keeps its look whether or not it is available.
 */
private fun rowAction(id: String, text: String, intent: ScreenIntent, enabled: Boolean, kit: KitLook): Action =
    Action(id = id, text = text, enabled = enabled, intent = intent, kit = kit)

/**
 * The words a row shows for the stored text [stored].
 *
 * Whitespace is not an address, so a blank row, a draft one or a cleared one,
 * reads the same as an empty one.
 */
private fun rowText(stored: String): String =
    if (stored.isBlank()) SettingsTexts.NOT_SET_TEXT else stored
