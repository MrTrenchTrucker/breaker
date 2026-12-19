package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.screen.training.TrainingActions
import dev.breaker.dictation.ui.screen.training.TrainingTexts
import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The Settings row that opens the training pages: a button with its help line, the model
 * in use, and, while Voice control is off, a line saying the trained phrases work only when
 * it is on. On a phone with no signed-in addressed session the row keeps its place with the
 * button unavailable and one line that says what to do first. The row sits in the Dictation
 * block under the Voice control switch.
 */

/** The node ids of the training row. */
internal object SettingsTrainIds {
    const val OPEN = "settings.train.open"
    const val HELP = "settings.train.help"
    const val USING = "settings.train.using"
    const val VOICE_OFF = "settings.train.voiceoff"
    const val LOCKED = "settings.train.locked"
}

/**
 * The hairline and the training row for [row], or an empty list when [row] is hidden. [row] is one of
 * the ROW constants of [TrainingControl]; [voiceOn] says whether Voice control is on. A locked row draws
 * its open button unavailable, so a press reaches nothing, with the sign-in line in place of the help
 * and model lines.
 */
internal fun trainRow(row: Int, voiceOn: Boolean): List<Node> {
    if (row == TrainingControl.ROW_HIDDEN) return emptyList()
    return listOf(
        TrimStripe(SettingsIds.HAIRLINE_TRAIN),
        Box(
            id = SettingsIds.TRAIN_ROW,
            background = PaletteSlot.BACKGROUND,
            gap = Space.S,
            children = when (row) {
                TrainingControl.ROW_LOCKED -> listOf(
                    Action(
                        SettingsTrainIds.OPEN, TrainingTexts.TITLE, enabled = false,
                        intent = ScreenIntent.Setup(TrainingActions.OPEN),
                        kit = KitLook.OUTLINED,
                    ),
                    bodyLabel(SettingsTrainIds.LOCKED, TrainingTexts.LOCKED_HINT, PaletteSlot.TEXT_MUTED),
                )
                else -> buildList<Node> {
                    add(Action(
                        SettingsTrainIds.OPEN, TrainingTexts.TITLE, intent = ScreenIntent.Setup(TrainingActions.OPEN),
                        kit = KitLook.OUTLINED,
                    ))
                    add(bodyLabel(SettingsTrainIds.HELP, TrainingTexts.SETTINGS_HELP, PaletteSlot.TEXT_MUTED))
                    add(bodyLabel(SettingsTrainIds.USING, TrainingTexts.usingLine(row == TrainingControl.ROW_TRAINED), PaletteSlot.TEXT_MUTED))
                    if (!voiceOn) add(bodyLabel(SettingsTrainIds.VOICE_OFF, TrainingTexts.VOICE_OFF, PaletteSlot.TEXT_MUTED))
                }
            },
        ),
    )
}
