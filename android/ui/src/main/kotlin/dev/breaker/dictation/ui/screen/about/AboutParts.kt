package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TrimStripe
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import dev.breaker.shared.infopages.AboutPart
import dev.breaker.shared.infopages.InfoSection

/* The parts of the About screen that are the same for everybody: the sections of the source, the buttons and the licences. */

/** The section of [sections] that [part] names: its title as a heading when it has one, then its paragraphs. */
internal fun sectionNodes(part: AboutPart, sections: List<InfoSection>): List<Node> = buildList {
    val section = AboutLayout.section(part, sections) ?: return@buildList
    section.title?.let {
        add(Label(AboutNodeIds.heading(part), it, TypeRole.BODY, PaletteSlot.TEXT))
        add(Spacer(AboutNodeIds.headingGap(part), Space.S))
    }
    section.paragraphs.forEachIndexed { index, text -> add(paragraphNode(part, AboutNodeIds.part(part, index), text)) }
}

/** One paragraph of [part]. The link word of the first part is a link; a paragraph without the word is plain text. */
private fun paragraphNode(part: AboutPart, id: String, text: String): Node {
    val link = AboutLayout.INTRO_LINK
    val start = if (part == AboutPart.INTRO) AboutLayout.linkStart(text) else -1
    if (start >= 0) {
        return LinkedText(id, text, PaletteSlot.TEXT, start, link.word.length, ScreenIntent.About(AboutActions.open(link.url)))
    }
    val muted = part == AboutPart.PRIVACY || part == AboutPart.CREDITS
    return Label(id, text, TypeRole.BODY, if (muted) PaletteSlot.TEXT_MUTED else PaletteSlot.TEXT)
}

/** The buttons, then what stands under them: the sentence of a link that did not open, and the open list of licences. */
internal fun buttonNodes(linkFailed: Boolean, licences: AboutLicences): List<Node> = buildList {
    AboutLayout.BUTTONS.forEachIndexed { index, button ->
        if (index > 0) add(Spacer(AboutNodeIds.buttonGap(button), Space.S))
        val action = button.url?.let { AboutActions.open(it) } ?: AboutActions.LICENCES
        add(
            Action(
                AboutNodeIds.button(button), button.label, emphasis = Emphasis.SECONDARY,
                intent = ScreenIntent.About(action), kit = KitLook.OUTLINED,
            ),
        )
    }
    if (linkFailed) add(mutedLabel(AboutNodeIds.LINK_FAILED, AboutTexts.LINK_FAILED))
    if (licences.open) addAll(licenceNodes(licences))
}

/**
 * A row for each licence file, with the open file's text under its row. A row is a box with a label and not a
 * button: a button draws its words in capitals on one line, which cuts a long title off. After every row, the last
 * one too, stands the hairline of the settings rows: one for each row, and under the open text of that row, not
 * between the two. Of a long text only the first piece is here; [laterPieces] are added under it by the host.
 */
private fun licenceNodes(licences: AboutLicences): List<Node> = buildList {
    AboutLayout.LICENSES.forEachIndexed { index, entry ->
        add(
            Box(
                AboutNodeIds.licence(index),
                onClick = ScreenIntent.About(AboutActions.licence(entry.file)),
                pad = Space.L,
                children = listOf(Label(AboutNodeIds.licenceTitle(index), entry.title, TypeRole.BODY, PaletteSlot.TEXT)),
            ),
        )
        val text = licences.text
        if (licences.shown == entry.file && text != null) add(mutedLabel(AboutNodeIds.LICENCE_TEXT, licencePieces(text).first()))
        add(TrimStripe(AboutNodeIds.licenceLine(index)))
    }
}

/** The pieces of the open licence text after the first, in order; none for a short text and while no text is open. */
internal fun laterPieces(licences: AboutLicences): List<Label> =
    licencePieces(licences.text.orEmpty()).drop(1).mapIndexed { index, piece -> mutedLabel(AboutNodeIds.licencePiece(index + 1), piece) }

internal fun mutedLabel(id: String, text: String): Label = Label(id, text, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
