package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.BottomStripes
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.settings.sectionLabel
import dev.breaker.dictation.ui.screen.titleBar
import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The recording page: the phrase to say, the count of recordings for it, the mic, and the
 * controls that follow a take. The mic is an empty slot the host fills with the overlay mic
 * view; the words under it are nodes. Each control is drawn only when the state offers it.
 */
internal class TrainingRecordScreen {

    /** The tree for the recording page in [state]. */
    fun render(state: RecordState): Screen = Screen(
        id = TrainingIds.RECORD_SCREEN,
        title = TrainingTexts.TITLE,
        nodes = buildList<Node> {
            addAll(titleBar(TrainingIds.RECORD_SCREEN, TrainingTexts.TITLE))
            add(Spacer(TrainingIds.RECORD_GAP_HEAD, Space.L))
            add(block(TrainingIds.RECORD_TEXT, buildList<Node> {
                add(sectionLabel(TrainingIds.RECORD_HEADING, TrainingTexts.RECORD_HEADING))
                add(mutedLine(TrainingIds.RECORD_PHRASE_OF, TrainingTexts.phraseOf(state.phrase)))
                add(centredLine(TrainingIds.RECORD_SAY, TrainingTexts.SAY_THIS_PHRASE, PaletteSlot.TEXT_MUTED))
                add(bigWord(TrainingIds.RECORD_PHRASE, TrainingTexts.phraseWord(state.phrase)))
                add(countLine(TrainingIds.RECORD_COUNT, TrainingTexts.progressLine(state.stored, state.usual, state.most))
                    .copy(description = TrainingTexts.progressDescription(state.stored, state.usual, state.most)))
                TrainingTexts.extraLine(state.stored, state.minimum)?.let { add(centredLine(TrainingIds.RECORD_EXTRA, it, PaletteSlot.TEXT_MUTED)) }
                add(mutedLine(TrainingIds.RECORD_SURROUNDINGS, TrainingTexts.SURROUNDINGS))
            }))
            add(Spacer(TrainingIds.RECORD_GAP_MIC, Space.XL))
            add(Box(id = TrainingIds.RECORD_MIC))
            add(Spacer(TrainingIds.RECORD_GAP_WORD, Space.S))
            add(block(TrainingIds.RECORD_WORDS, buildList<Node> {
                add(bigWord(TrainingIds.RECORD_MIC_WORD, if (state.recording) TrainingTexts.STOP else TrainingTexts.RECORD))
                TrainingTexts.limitLine(state.minSeconds, state.maxSeconds)?.let { add(centredLine(TrainingIds.RECORD_LIMIT, it, PaletteSlot.TEXT_MUTED)) }
                if (state.recording) add(centredLine(TrainingIds.RECORD_RECORDING, TrainingTexts.RECORDING_LINE, PaletteSlot.TEXT_MUTED))
                noteLine(state)?.let { add(it) }
            }))
            add(Spacer(TrainingIds.RECORD_GAP_BUTTONS, Space.L))
            add(block(TrainingIds.RECORD_BUTTONS, buttons(state)))
            if (state.anyStored) add(mutedLine(TrainingIds.RECORD_LEAVE, TrainingTexts.STAY_NOTE))
            else add(mutedLine(TrainingIds.RECORD_EMPTY, TrainingTexts.NOTHING_YET))
            add(BottomStripes(TrainingIds.RECORD_STRIPE, plain = true))
        },
    )

    /** The controls the page offers in [state], in the order they are drawn. */
    private fun buttons(state: RecordState): List<Node> = buildList<Node> {
        if (state.tryAgainOffered) add(Action(
            TrainingIds.RECORD_TRY_AGAIN, TrainingTexts.TRY_AGAIN, emphasis = Emphasis.PRIMARY,
            intent = ScreenIntent.Setup(TrainingActions.TRY_AGAIN), kit = KitLook.RAISED, description = TrainingTexts.TRY_AGAIN_LABEL,
        ))
        if (state.keepOffered) add(Action(
            TrainingIds.RECORD_KEEP, TrainingTexts.KEEP, emphasis = Emphasis.PRIMARY,
            intent = ScreenIntent.Setup(TrainingActions.KEEP), kit = KitLook.RAISED, description = TrainingTexts.KEEP_LABEL,
        ))
        if (state.deleteLastOffered) add(Action(
            TrainingIds.RECORD_DELETE_LAST, TrainingTexts.DELETE_LAST, emphasis = Emphasis.DESTRUCTIVE,
            intent = ScreenIntent.Setup(TrainingActions.DELETE_LAST), kit = KitLook.DANGER, description = TrainingTexts.DELETE_LAST_LABEL,
        ))
        if (state.nextOffered) add(Action(
            TrainingIds.RECORD_NEXT, nextWord(state.phrase), emphasis = Emphasis.PRIMARY,
            intent = ScreenIntent.Setup(TrainingActions.NEXT), kit = KitLook.RAISED,
        ))
    }

    /** The word of the control that leaves this phrase: Done recording for the send phrase, else Next phrase. */
    private fun nextWord(phrase: Int): String =
        if (phrase > 1) TrainingTexts.DONE_RECORDING else TrainingTexts.NEXT_PHRASE

    /** The line about the last take or the last delete; the sent line when no recording is kept on the phone; else null. */
    private fun noteLine(state: RecordState): Label? {
        val text: String = noteWord(state.note) ?: if (state.sentToServerOffered) TrainingTexts.SENT_TO_SERVER else return null
        return noticeLine(TrainingIds.RECORD_NOTE, text, danger = state.note != RecordNote.NONE && state.note != RecordNote.DELETED)
    }

    /** The words of each note, or null for none. */
    private fun noteWord(note: RecordNote): String? = when (note) {
        RecordNote.NONE -> null
        RecordNote.TOO_SHORT -> TrainingTexts.TOO_SHORT
        RecordNote.TOO_LONG -> TrainingTexts.TOO_LONG
        RecordNote.SILENT -> TrainingTexts.SILENT
        RecordNote.MIC_NOT_STARTED -> TrainingTexts.MIC_NOT_STARTED
        RecordNote.MIC_TAKEN -> TrainingTexts.MIC_TAKEN
        RecordNote.MIC_PERMISSION -> TrainingTexts.MIC_PERMISSION
        RecordNote.MIC_TAKEN_MID_TAKE -> TrainingTexts.MIC_TAKEN_MID_TAKE
        RecordNote.MIC_FAILED -> TrainingTexts.MIC_FAILED
        RecordNote.NOT_SAVED -> TrainingTexts.NOT_SAVED
        RecordNote.DELETED -> TrainingTexts.DELETED
        RecordNote.DELETE_FAILED -> TrainingTexts.DELETE_FAILED
    }
}
