package dev.breaker.dictation.ui.screen.changepassword

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot

/**
 * The kit node below the last box. While the question about lost agent results stands it holds the
 * question and its two controls, with no submit control; else the submit control and, when the state
 * shows one, the state line. One control at a time is the raised main button: the submit control, or
 * the control that changes the password anyway.
 */
internal fun changePasswordBottom(state: ChangePasswordState): Box = Box(
    id = "changepassword.bottom",
    background = PaletteSlot.BACKGROUND,
    children = buildList {
        val line = state.line()?.let { Label("changepassword.line", it, TypeRole.BODY, PaletteSlot.TEXT_MUTED) }
        if (state is ChangePasswordState.AskingLostResults) {
            line?.let { add(it) }
            add(Spacer(ChangePasswordNodeIds.GAP_BUTTON, Space.S))
            add(control(ChangePasswordNodeIds.ANYWAY, ChangePasswordTexts.ANYWAY, main = true))
            add(Spacer(ChangePasswordNodeIds.GAP_BETWEEN, Space.S))
            add(control(ChangePasswordNodeIds.LEAVE, ChangePasswordTexts.LEAVE, main = false))
        } else {
            add(Spacer(ChangePasswordNodeIds.GAP_BUTTON, Space.S))
            add(control(ChangePasswordNodeIds.SUBMIT, ChangePasswordTexts.SUBMIT, main = true))
            line?.let {
                add(Spacer(ChangePasswordNodeIds.GAP_LINE, Space.S))
                add(it)
            }
        }
    },
)

/** A control of this screen: it reports its own id. It is the raised main button when [main] is true, else outlined. */
private fun control(id: String, text: String, main: Boolean): Action = Action(
    id, text, emphasis = if (main) Emphasis.PRIMARY else Emphasis.SECONDARY,
    intent = ScreenIntent.Setup(id), kit = if (main) KitLook.RAISED else KitLook.OUTLINED,
)
