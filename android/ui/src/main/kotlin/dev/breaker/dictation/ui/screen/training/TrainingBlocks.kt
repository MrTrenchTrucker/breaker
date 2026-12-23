package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TextAlign
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.settings.bodyLabel
import dev.breaker.dictation.ui.theme.PaletteSlot

/*
 * The small blocks both training screens are built from. Each one is one existing
 * node with the words and slot it is given: no colour, size or style of its own.
 */

/** A line in the muted slot, the style of the explanations under a control. */
internal fun mutedLine(id: String, text: String): Label = bodyLabel(id, text, PaletteSlot.TEXT_MUTED)

/** A status line in the text slot, or in the danger slot when [danger] is true. */
internal fun noticeLine(id: String, text: String, danger: Boolean): Label =
    bodyLabel(id, text, if (danger) PaletteSlot.DANGER else PaletteSlot.TEXT)

/** The line that says the work is finished: the display role in its bold face, the face of the page title, in the text slot. */
internal fun doneLine(id: String, text: String): Label =
    Label(id = id, text = text, role = TypeRole.DISPLAY, color = PaletteSlot.TEXT, italic = true)

/** A centred body line in [color]. */
internal fun centredLine(id: String, text: String, color: PaletteSlot): Label =
    Label(id = id, text = text, role = TypeRole.BODY, color = color, align = TextAlign.CENTER)

/** The large word of a phrase or a control: the display role in capitals, centred, in the text slot. */
internal fun bigWord(id: String, text: String): Label =
    Label(id = id, text = text, role = TypeRole.DISPLAY, color = PaletteSlot.TEXT, align = TextAlign.CENTER, caps = true)

/** The count of one phrase's recordings: the display role in the text slot, centred, the main line under the phrase. */
internal fun countLine(id: String, text: String): Label =
    Label(id = id, text = text, role = TypeRole.DISPLAY, color = PaletteSlot.TEXT, align = TextAlign.CENTER)

/** A block of lines or controls on the page background, with the block gap between each two. */
internal fun block(id: String, children: List<Node>): Box =
    Box(id = id, background = PaletteSlot.BACKGROUND, gap = Space.S, children = children)
