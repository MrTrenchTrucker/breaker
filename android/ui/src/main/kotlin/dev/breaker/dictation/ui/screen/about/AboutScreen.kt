package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.titleBar
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import dev.breaker.shared.infopages.AboutPart
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import dev.breaker.shared.infopages.InfoSection

/**
 * The About screen, described as nodes and nothing else.
 *
 * The screen begins with the shared title bar and its back arrow. Under it stand the parts of [AboutLayout], in the
 * order of that layout, which the website draws too: the sentences come from the shared About source, the live
 * values of the setup card from the app. A part that has nothing to draw takes no room.
 *
 * [modelNotices] is taken and not drawn: a licence text is shown only when its row in the list of licences is
 * tapped, and the notice of the speech model is one of those files.
 */
internal class AboutScreen(
    @Suppress("UNUSED_PARAMETER") modelNotices: List<String> = emptyList(),
    private val versionName: String? = null,
    private val versionCode: Long? = null,
    private val sections: List<InfoSection> = InfoPages.sections(InfoPage.ABOUT, InfoPlatform.APP),
) {

    /** What the host knows about the server, set before a drawing; null draws no server row. */
    var server: AboutServer? = null

    /** The models the user's server has another copy of, set before a drawing; none until the app has looked. */
    var modelUpdates: AboutModelUpdates = AboutModelUpdates()

    /** The list of licences: closed until its button is tapped. */
    var licences: AboutLicences = AboutLicences()

    /** Whether the last tap was on a link that no app on the phone could open. */
    var linkFailed: Boolean = false

    /** Builds the tree: the title bar, then every part of the layout with a gap between two parts. */
    fun render(state: AboutState = AboutState()): Screen = Screen(
        id = AboutNodeIds.SCREEN,
        title = AboutTexts.TITLE,
        nodes = buildList {
            addAll(titleBar(AboutNodeIds.SCREEN, AboutTexts.TITLE))
            add(Box(AboutNodeIds.BACKGROUND, PaletteSlot.BACKGROUND))
            add(Spacer(AboutNodeIds.GAP_HEAD, Space.L))
            val drawn = AboutLayout.PARTS.map { it to nodesOf(it, state) }.filter { (_, nodes) -> nodes.isNotEmpty() }
            drawn.forEachIndexed { index, (part, nodes) ->
                if (index > 0) add(Spacer(AboutNodeIds.gap(part), Space.L))
                addAll(nodes)
            }
        },
    )

    private fun nodesOf(part: AboutPart, state: AboutState): List<Node> = when (part) {
        AboutPart.SETUP -> listOf(setupCard(AboutTexts.versionLine(versionName, versionCode), server, state, modelUpdates))
        AboutPart.BUTTONS -> buttonNodes(linkFailed, licences)
        AboutPart.INTRO, AboutPart.PRIVACY, AboutPart.CREDITS, AboutPart.CONVOY -> sectionNodes(part, sections)
    }
}
