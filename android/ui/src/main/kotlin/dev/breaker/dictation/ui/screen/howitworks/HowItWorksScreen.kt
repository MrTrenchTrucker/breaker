package dev.breaker.dictation.ui.screen.howitworks

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.titleBar
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import dev.breaker.shared.infopages.InfoSection

/**
 * The How it works screen, described as nodes and nothing else.
 *
 * The screen begins with the shared title bar and its back arrow. Every section under it comes from the
 * shared source of the information pages, which the website reads too, so no sentence of the page is written
 * here.
 */
internal class HowItWorksScreen(
    val sections: List<InfoSection> = InfoPages.sections(InfoPage.HOW_IT_WORKS, InfoPlatform.APP),
) {

    /** Builds the tree: the title bar, then each section of [sections] in order. */
    fun render(): Screen = Screen(
        id = HowItWorksNodeIds.SCREEN,
        title = HowItWorksTexts.TITLE,
        nodes = buildList {
            addAll(titleBar(HowItWorksNodeIds.SCREEN, HowItWorksTexts.TITLE))
            add(Box(HowItWorksNodeIds.BACKGROUND, PaletteSlot.BACKGROUND))
            sections.forEach { addAll(nodesOf(it)) }
        },
    )

    /** The heading when the section has one, the paragraphs, and the empty slot of the picture when it has one. */
    private fun nodesOf(section: InfoSection): List<Node> = buildList {
        val id = section.id
        val title = section.title
        if (title != null) {
            add(Spacer(HowItWorksNodeIds.gapOver(id), Space.L))
            add(Label(HowItWorksNodeIds.heading(id), title, TypeRole.BODY, PaletteSlot.TEXT))
            add(Spacer(HowItWorksNodeIds.gapUnder(id), Space.XS))
        }
        section.paragraphs.forEachIndexed { n, paragraph ->
            if (n > 0) add(Spacer(HowItWorksNodeIds.gapWhy(id, n), Space.XS))
            add(Label(HowItWorksNodeIds.why(id, n), paragraph, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
        }
        if (section.picture != null) {
            add(Spacer(HowItWorksNodeIds.gapPicture(id), Space.S))
            add(Box(HowItWorksNodeIds.picture(id)))
        }
    }
}
