package dev.breaker.dictation.ui.screen.changepassword

import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.Spacer
import dev.breaker.dictation.ui.screen.titleBar

/** The kit nodes above the first box: the shared title bar with its back arrow, and the gap under it. */
internal fun changePasswordHead(): List<Node> = buildList {
    addAll(titleBar(ChangePasswordNodeIds.SCREEN, ChangePasswordTexts.TITLE))
    add(Spacer(ChangePasswordNodeIds.GAP_HEAD, Space.L))
}
