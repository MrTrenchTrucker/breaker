package dev.breaker.dictation.ui.screen.howitworks

import dev.breaker.dictation.ui.screen.firstrun.FirstRunPage

/** The ids of the How it works screen's nodes. */
internal object HowItWorksNodeIds {
    const val SCREEN = "howitworks"
    const val BACKGROUND = "howitworks.background"
    const val TITLE = "howitworks.title"
    const val PREFIX = "howitworks.item"

    /** The gap over the heading of [page]. */
    fun gapOver(page: FirstRunPage): String = "$PREFIX.${page.name}.gap.over"

    /** The gap between the heading of [page] and its reason. */
    fun gapUnder(page: FirstRunPage): String = "$PREFIX.${page.name}.gap.under"
}
