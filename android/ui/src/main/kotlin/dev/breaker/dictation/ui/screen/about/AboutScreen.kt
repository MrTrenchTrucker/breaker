package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot

/**
 * The About screen, described as nodes and nothing else.
 *
 * The screen shows two lines, what Breaker does and the license, then one line for each model notice
 * it was given, in order, then the version line when the name and the code of the installed build are given.
 *
 * The rows the decision allows and the one status sentence it names are added after them;
 * which rows and which sentence is [decideAbout]'s answer, not this screen's.
 */
internal class AboutScreen(
    private val modelNotices: List<String> = emptyList(),
    private val versionName: String? = null,
    private val versionCode: Long? = null,
) {

    /** Builds the tree: the title, the body lines, the notices given, the version line, and the rows and the sentence from the decision. */
    fun render(state: AboutState = AboutState()): Screen {
        val decision = decideAbout(state)
        return Screen(
            id = AboutNodeIds.SCREEN,
            title = AboutTexts.TITLE,
            nodes = buildList {
                add(Box(AboutNodeIds.BACKGROUND, PaletteSlot.BACKGROUND))
                add(Label(AboutNodeIds.TITLE, AboutTexts.TITLE, TypeRole.DISPLAY, PaletteSlot.TEXT))
                add(Label(AboutNodeIds.LINE_1, AboutTexts.LINE_1, TypeRole.BODY, PaletteSlot.TEXT))
                add(Label(AboutNodeIds.LINE_2, AboutTexts.LINE_2, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
                modelNotices.forEachIndexed { index, notice -> add(Label(AboutNodeIds.notice(index), notice, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
                AboutTexts.versionLine(versionName, versionCode)?.let { add(Label(AboutNodeIds.VERSION, it, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
                // CHECK row: admin only
                if (state.admin && AboutActions.CHECK in decision.rows) {
                    add(Action(AboutNodeIds.CHECK, AboutTexts.CHECK_LABEL, intent = ScreenIntent.About(AboutActions.CHECK)))
                }
                // INSTALL row: any signed-in user when update offered
                if (AboutActions.INSTALL in decision.rows) {
                    add(Action(AboutNodeIds.INSTALL, AboutTexts.INSTALL, intent = ScreenIntent.About(AboutActions.INSTALL)))
                }
                // Status sentence: any signed-in user when decision provides one
                decision.sentence?.let { add(Label(AboutNodeIds.STATUS, it, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
            },
        )
    }
}
