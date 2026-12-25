package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.DownloadControl
import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The Settings row that says how the voice phrases stand: ready, downloading or missing. The phrases
 * are the small model that hears "Breaker Breaker" and "And I'm gone". While they are missing the row
 * offers one button that asks the app to download them, and on mobile data its line is the question the
 * button answers. When the download that the button asked for is refused, the app's sentence stands under
 * the line. The row sits directly under the Voice control switch and is drawn only while the
 * switch is on.
 */

/** The node ids of the voice phrases' row. */
internal object SettingsPhraseIds {
    const val HAIRLINE = "settings.hairline.phrases"
    const val ROW = "settings.phrases"
    const val LINE = "settings.phrases.line"
    const val REFUSED = "settings.phrases.refused"
    const val DOWNLOAD = "settings.phrases.download"
}

/** The action name a [ScreenIntent.Setup] carries for the voice phrases. */
internal object PhraseActions {
    /** Download the voice phrases, also on mobile data: the press is the yes. */
    const val DOWNLOAD = "phrases-download"
}

/** What the voice phrases' row shows; the sizes are the megabytes the phone shows. */
internal sealed class PhraseRow {
    /** The phrases can be heard: their model, or a trained one, is on the phone. */
    object Ready : PhraseRow()

    /** Their download of [sizeMb] megabytes runs. */
    data class Downloading(val sizeMb: Int) : PhraseRow()

    /** They are missing and the phone is on mobile data, so the download of [sizeMb] megabytes is asked for. */
    data class Ask(val sizeMb: Int) : PhraseRow()

    /** They are missing and the phone is not on mobile data. */
    object Missing : PhraseRow()

    /** They are still missing, as [row] says, because the download was refused for the reason in [sentence]. */
    data class Refused(val row: PhraseRow, val sentence: String) : PhraseRow()
}

/** The row for [state], one of the PHRASES_ constants of [DownloadControl]; null, which draws nothing, for any other number. */
internal fun phraseRowOf(state: Int, sizeMb: Int): PhraseRow? = when (state) {
    DownloadControl.PHRASES_READY -> PhraseRow.Ready
    DownloadControl.PHRASES_DOWNLOADING -> PhraseRow.Downloading(sizeMb)
    DownloadControl.PHRASES_ASK -> PhraseRow.Ask(sizeMb)
    DownloadControl.PHRASES_MISSING -> PhraseRow.Missing
    else -> null
}

/**
 * [row] with the app's [sentence] for a refused download. The sentence belongs to missing phrases only, so any other
 * row stays as it is, and so does every row when [sentence] is null or blank.
 */
internal fun refusedPhraseRow(row: PhraseRow?, sentence: String?): PhraseRow? = when {
    row == null || sentence.isNullOrBlank() -> row
    isMissing(row) -> PhraseRow.Refused(row, sentence)
    else -> row
}

private fun isMissing(row: PhraseRow): Boolean =
    row is PhraseRow.Ask || row is PhraseRow.Missing || row is PhraseRow.Refused

/**
 * The hairline and the row for [state], or an empty list when [state] is null or Voice control is off ([voiceOn]).
 * The download button is drawn only while the phrases are missing.
 */
internal fun phraseRow(state: PhraseRow?, voiceOn: Boolean): List<Node> {
    if (state == null || !voiceOn) return emptyList()
    val missing = isMissing(state)
    return listOf(
        TrimStripe(SettingsPhraseIds.HAIRLINE),
        Box(
            id = SettingsPhraseIds.ROW,
            background = PaletteSlot.BACKGROUND,
            gap = Space.S,
            children = buildList<Node> {
                add(bodyLabel(SettingsPhraseIds.LINE, phraseLine(state), if (missing) PaletteSlot.TEXT else PaletteSlot.TEXT_MUTED))
                if (state is PhraseRow.Refused) add(bodyLabel(SettingsPhraseIds.REFUSED, state.sentence, PaletteSlot.DANGER))
                if (missing) add(phraseDownloadButton())
            },
        ),
    )
}

/** The sentence of [state]. */
private fun phraseLine(state: PhraseRow): String = when (state) {
    is PhraseRow.Ready -> SettingsTexts.PHRASES_READY
    is PhraseRow.Downloading -> SettingsTexts.phrasesDownloading(state.sizeMb)
    is PhraseRow.Ask -> SettingsTexts.phrasesAsk(state.sizeMb)
    is PhraseRow.Missing -> SettingsTexts.PHRASES_MISSING
    is PhraseRow.Refused -> phraseLine(state.row)
}

/** The one button of the row, in the look of the speech model's Download. */
private fun phraseDownloadButton(): Action = Action(
    id = SettingsPhraseIds.DOWNLOAD,
    text = SettingsTexts.PHRASES_DOWNLOAD,
    emphasis = Emphasis.PRIMARY,
    intent = ScreenIntent.Setup(PhraseActions.DOWNLOAD),
    kit = KitLook.RAISED,
)
