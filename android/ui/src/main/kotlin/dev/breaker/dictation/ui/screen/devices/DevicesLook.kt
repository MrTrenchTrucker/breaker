package dev.breaker.dictation.ui.screen.devices

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.titleBar

/*
 * The look of the Devices screen's head and of its buttons. Every button of this screen signs out
 * another device, so each has the danger look, and the screen has no raised main button.
 */

/** The nodes the screen begins with: the shared title bar with its back arrow, and the gap under it. */
internal fun devicesHead(): List<Node> =
    titleBar(DevicesNodeIds.SCREEN, DevicesTexts.TITLE) + Spacer(DevicesNodeIds.GAP_HEAD, Space.L)

/** A button that signs out other devices: it reports its own id [action] and shows [text]. */
internal fun signOutButton(action: String, text: String): Action = Action(
    action, text, emphasis = Emphasis.DESTRUCTIVE,
    intent = ScreenIntent.Setup(action), kit = KitLook.DANGER,
)
