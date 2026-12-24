package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.InfoSection

/* The parts of the About screen that are drawn from the shared source and from the facts the host holds. */

/** The id of the section of the shared source that says what Breaker is. */
internal const val SECTION_WHAT = "what"

/** The id of the section of the shared source about privacy. */
internal const val SECTION_PRIVACY = "privacy"

/** The id of the section that names the speech engines; it is drawn muted, as on the website. */
private const val SECTION_ENGINES = "engines"

/** The paragraphs of [section] as labels in [color]; the first keeps [id], each later one adds its number after a dot. */
internal fun paragraphNodes(section: InfoSection, id: String, color: PaletteSlot): List<Node> =
    section.paragraphs.mapIndexed { n, paragraph ->
        Label(if (n == 0) id else "$id.$n", paragraph, TypeRole.BODY, color)
    }

/** The server's address, whether it answers and its version, in that order; nothing without an address. */
internal fun serverNodes(server: AboutServer?): List<Node> = buildList {
    val address = server?.address
    if (address.isNullOrBlank()) return@buildList
    val state = when (server.connected) {
        true -> AboutTexts.SERVER_CONNECTED
        false -> AboutTexts.SERVER_NOT_CONNECTED
        null -> AboutTexts.SERVER_CHECKING
    }
    add(mutedLabel(AboutNodeIds.SERVER_ADDRESS, AboutTexts.serverAddress(address)))
    add(mutedLabel(AboutNodeIds.SERVER_STATE, state))
    val version = server.version
    if (!version.isNullOrBlank()) add(mutedLabel(AboutNodeIds.SERVER_VERSION, AboutTexts.serverVersion(version)))
}

/** The licences button and, while the list is open, a row for each file with the open file's text under it. */
internal fun licenceNodes(licences: AboutLicences?): List<Node> = buildList {
    if (licences == null || licences.names.isEmpty()) return@buildList
    add(Spacer(AboutNodeIds.GAP_LICENCES, Space.M))
    add(
        Action(
            AboutNodeIds.LICENCES, AboutTexts.LICENCES_LABEL, emphasis = Emphasis.SECONDARY,
            intent = ScreenIntent.About(AboutActions.LICENCES), kit = KitLook.OUTLINED,
        ),
    )
    if (!licences.open) return@buildList
    licences.names.forEachIndexed { index, name ->
        add(
            Action(
                AboutNodeIds.licence(index), name.substringAfterLast('/'),
                intent = ScreenIntent.About(AboutActions.licence(name)), kit = KitLook.TEXT,
            ),
        )
        val text = licences.text
        if (licences.shown == name && text != null) add(mutedLabel(AboutNodeIds.LICENCE_TEXT, text))
    }
}

/**
 * The sections that stand after the live rows: every one but what and privacy, in file order. The colours are
 * the website's: the engines and every later paragraph muted, the rest in the text colour.
 */
internal fun laterNodes(sections: List<InfoSection>): List<Node> = buildList {
    val later = sections.filterNot { it.id == SECTION_WHAT || it.id == SECTION_PRIVACY }
    if (later.isEmpty()) return@buildList
    add(Spacer(AboutNodeIds.GAP_MORE, Space.L))
    for (section in later) {
        val id = AboutNodeIds.section(section.id)
        section.title?.let { add(Label("$id.heading", it, TypeRole.BODY, PaletteSlot.TEXT)) }
        section.paragraphs.forEachIndexed { n, paragraph ->
            val color = if (section.id == SECTION_ENGINES || n > 0) PaletteSlot.TEXT_MUTED else PaletteSlot.TEXT
            add(Label(if (n == 0) id else "$id.$n", paragraph, TypeRole.BODY, color))
        }
    }
}

private fun mutedLabel(id: String, text: String): Label = Label(id, text, TypeRole.BODY, PaletteSlot.TEXT_MUTED)
