package dev.breaker.dictation.ui.screen.about

/** The ids of the About screen's nodes. */
internal object AboutNodeIds {
    const val SCREEN = "about"
    const val BACKGROUND = "about.background"
    const val TITLE = "about.title"
    const val LINE_1 = "about.line1"
    const val LINE_2 = "about.line2"
    const val NOTICES = "about.notices"
    const val VERSION = "about.version"
    const val CHECK = "about.check"
    const val INSTALL = "about.install"
    const val STATUS = "about.status"

    /** The gap under the title bar. */
    const val GAP_HEAD = "about.gap.head"

    /** The gap over the first button. */
    const val GAP_ROWS = "about.gap.rows"

    /** The gap between the check button and the install button. */
    const val GAP_BETWEEN = "about.gap.between"

    /** The gap between the last button and the status sentence. */
    const val GAP_STATUS = "about.gap.status"

    /** The id of the notice at [index]: the first keeps NOTICES, each later one adds its index after a dot. */
    fun notice(index: Int): String = if (index == 0) NOTICES else "$NOTICES.$index"
}
