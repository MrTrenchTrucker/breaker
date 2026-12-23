package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.screen.titleBar
import dev.breaker.dictation.ui.theme.PaletteSlot

/**
 * The About screen, described as nodes and nothing else.
 *
 * The screen begins with the shared title bar and its back arrow.
 *
 * It shows two lines, what Breaker does and the license, then one line for each model notice
 * it was given, in order, then the version line when the name and the code of the installed build are given.
 *
 * The rows the decision allows and the one status sentence it names are added after them;
 * which rows and which sentence is [decideAbout]'s answer, not this screen's. One row at a time is
 * the raised main button: the install row while it is offered, else the check row.
 */
internal class AboutScreen(
    private val modelNotices: List<String> = emptyList(),
    private val versionName: String? = null,
    private val versionCode: Long? = null,
) {

    /** Builds the tree: the title bar, the body lines, the notices given, the version line, and the rows and the sentence from the decision. */
    fun render(state: AboutState = AboutState()): Screen {
        val decision = decideAbout(state)
        val checkShown = state.admin && AboutActions.CHECK in decision.rows
        val installShown = AboutActions.INSTALL in decision.rows
        return Screen(
            id = AboutNodeIds.SCREEN,
            title = AboutTexts.TITLE,
            nodes = buildList {
                addAll(titleBar(AboutNodeIds.SCREEN, AboutTexts.TITLE))
                add(Box(AboutNodeIds.BACKGROUND, PaletteSlot.BACKGROUND))
                add(Spacer(AboutNodeIds.GAP_HEAD, Space.L))
                add(Label(AboutNodeIds.LINE_1, AboutTexts.LINE_1, TypeRole.BODY, PaletteSlot.TEXT))
                add(Label(AboutNodeIds.LINE_2, AboutTexts.LINE_2, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
                modelNotices.forEachIndexed { index, notice -> add(Label(AboutNodeIds.notice(index), notice, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
                AboutTexts.versionLine(versionName, versionCode)?.let { add(Label(AboutNodeIds.VERSION, it, TypeRole.BODY, PaletteSlot.TEXT_MUTED)) }
                if (checkShown || installShown) add(Spacer(AboutNodeIds.GAP_ROWS, Space.L))
                // CHECK row: admin only
                if (checkShown) add(row(AboutNodeIds.CHECK, AboutTexts.CHECK_LABEL, AboutActions.CHECK, main = !installShown))
                if (checkShown && installShown) add(Spacer(AboutNodeIds.GAP_BETWEEN, Space.S))
                // INSTALL row: any signed-in user when update offered
                if (installShown) add(row(AboutNodeIds.INSTALL, AboutTexts.INSTALL, AboutActions.INSTALL, main = true))
                // Status sentence: any signed-in user when decision provides one
                decision.sentence?.let {
                    if (checkShown || installShown) add(Spacer(AboutNodeIds.GAP_STATUS, Space.S))
                    add(Label(AboutNodeIds.STATUS, it, TypeRole.BODY, PaletteSlot.TEXT_MUTED))
                }
            },
        )
    }

    /** One tappable row: the raised main button when [main] is true, else the outlined button. */
    private fun row(id: String, text: String, action: String, main: Boolean): Action = Action(
        id, text, emphasis = if (main) Emphasis.PRIMARY else Emphasis.SECONDARY,
        intent = ScreenIntent.About(action), kit = if (main) KitLook.RAISED else KitLook.OUTLINED,
    )
}
