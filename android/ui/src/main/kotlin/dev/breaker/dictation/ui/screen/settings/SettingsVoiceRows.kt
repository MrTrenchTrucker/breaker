package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.VoiceListenWhen
import dev.breaker.dictation.core.model.VoiceSensitivity
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.SegmentCell
import dev.breaker.dictation.ui.screen.SegmentedRow
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The spoken-phrase rows under the Voice control switch. Listens says when the
 * phrases are heard; Sensitivity says how readily they are taken as heard. Each row
 * is a heading, its cells with the stored choice selected, and a help line, the
 * same shape as the wake-gesture block. A cell asks for its enum name under the key
 * of its row. The rows are drawn only while the switch is on.
 */

/** The node ids and the stored keys of the spoken-phrase rows. */
internal object VoiceRowIds {
    const val KEY_LISTEN_WHEN = "voice_listen_when"
    const val KEY_SENSITIVITY = "voice_sensitivity"

    const val HAIRLINE_LISTENS = "settings.hairline.listens"
    const val LISTENS_ROW = "settings.listens"
    const val LISTENS_HEADING = "settings.listens.heading"
    const val LISTENS_CELLS = "settings.listens.cells"
    const val LISTENS_CELL_PREFIX = "settings.listens."
    const val LISTENS_HELP = "settings.listens.help"

    const val HAIRLINE_SENSITIVITY = "settings.hairline.sensitivity"
    const val SENSITIVITY_ROW = "settings.sensitivity"
    const val SENSITIVITY_HEADING = "settings.sensitivity.heading"
    const val SENSITIVITY_CELLS = "settings.sensitivity.cells"
    const val SENSITIVITY_CELL_PREFIX = "settings.sensitivity."
    const val SENSITIVITY_HELP = "settings.sensitivity.help"
}

/**
 * The rows, each after a hairline, while Voice control is on; an empty list while it is off.
 */
internal fun voiceSettingsRows(held: AppSettings): List<Node> {
    if (!held.wakeListening) return emptyList()
    return listOf(
        TrimStripe(VoiceRowIds.HAIRLINE_LISTENS),
        listensRow(held),
        TrimStripe(VoiceRowIds.HAIRLINE_SENSITIVITY),
        sensitivityRow(held),
    )
}

/** The Listens row: its heading, the choices as cells with the stored choice selected, and its line. */
private fun listensRow(held: AppSettings): Box = Box(
    id = VoiceRowIds.LISTENS_ROW,
    background = PaletteSlot.BACKGROUND,
    gap = Space.S,
    children = listOf(
        sectionLabel(VoiceRowIds.LISTENS_HEADING, SettingsTexts.LISTENS_LABEL),
        SegmentedRow(
            id = VoiceRowIds.LISTENS_CELLS,
            cells = listOf(
                listenCell(VoiceListenWhen.ALWAYS, SettingsTexts.LISTENS_ANYWHERE, held.voiceListenWhen),
                listenCell(VoiceListenWhen.KEYBOARD_ONLY, SettingsTexts.LISTENS_KEYBOARD_UP, held.voiceListenWhen),
            ),
        ),
        bodyLabel(VoiceRowIds.LISTENS_HELP, SettingsTexts.LISTENS_HELP, PaletteSlot.TEXT_MUTED),
    ),
)

/** The Sensitivity row: its heading, the levels as cells with the stored level selected, and its line. */
private fun sensitivityRow(held: AppSettings): Box = Box(
    id = VoiceRowIds.SENSITIVITY_ROW,
    background = PaletteSlot.BACKGROUND,
    gap = Space.S,
    children = listOf(
        sectionLabel(VoiceRowIds.SENSITIVITY_HEADING, SettingsTexts.SENSITIVITY_LABEL),
        SegmentedRow(
            id = VoiceRowIds.SENSITIVITY_CELLS,
            cells = listOf(
                sensitivityCell(VoiceSensitivity.LOW, SettingsTexts.SENSITIVITY_LOW, held.voiceSensitivity),
                sensitivityCell(VoiceSensitivity.NORMAL, SettingsTexts.SENSITIVITY_NORMAL, held.voiceSensitivity),
                sensitivityCell(VoiceSensitivity.HIGH, SettingsTexts.SENSITIVITY_HIGH, held.voiceSensitivity),
            ),
        ),
        bodyLabel(VoiceRowIds.SENSITIVITY_HELP, SettingsTexts.SENSITIVITY_HELP, PaletteSlot.TEXT_MUTED),
    ),
)

/** The Listens cell: its words, the choice it asks for by name, and whether it is the stored choice. */
private fun listenCell(mode: VoiceListenWhen, text: String, held: VoiceListenWhen): SegmentCell = SegmentCell(
    id = VoiceRowIds.LISTENS_CELL_PREFIX + mode.name,
    text = text,
    selected = held == mode,
    intent = ScreenIntent.SetSetting(VoiceRowIds.KEY_LISTEN_WHEN, mode.name),
)

/** The Sensitivity cell: its words, the level it asks for by name, and whether it is the stored level. */
private fun sensitivityCell(level: VoiceSensitivity, text: String, held: VoiceSensitivity): SegmentCell = SegmentCell(
    id = VoiceRowIds.SENSITIVITY_CELL_PREFIX + level.name,
    text = text,
    selected = held == level,
    intent = ScreenIntent.SetSetting(VoiceRowIds.KEY_SENSITIVITY, level.name),
)
