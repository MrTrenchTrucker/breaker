package dev.breaker.dictation.ui.screen

import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The confirmation block: a question, a note under it, a filled confirm button and an outlined
 * cancel button under that, on the surface fill. Every screen that asks before it removes
 * something builds it here.
 */

/**
 * The confirmation block with the given ids, words and intents. [confirmLook] is the look of the
 * confirm button: raised, or the danger look where the confirm deletes for good.
 */
internal fun confirmBlock(
    blockId: String,
    questionId: String,
    question: String,
    noteId: String,
    note: String,
    confirmId: String,
    confirmText: String,
    confirmIntent: ScreenIntent,
    cancelId: String,
    cancelText: String,
    cancelIntent: ScreenIntent,
    confirmLook: KitLook = KitLook.RAISED,
): Box = Box(
    id = blockId,
    background = PaletteSlot.SURFACE,
    pad = Space.L,
    gap = Space.S,
    children = listOf(
        Label(questionId, question, TypeRole.BODY, PaletteSlot.TEXT),
        Label(noteId, note, TypeRole.BODY, PaletteSlot.TEXT_MUTED),
        Action(confirmId, confirmText, intent = confirmIntent, kit = confirmLook),
        Action(cancelId, cancelText, intent = cancelIntent, kit = KitLook.OUTLINED),
    ),
)
