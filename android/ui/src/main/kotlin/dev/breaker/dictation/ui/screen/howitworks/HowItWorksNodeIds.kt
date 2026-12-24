package dev.breaker.dictation.ui.screen.howitworks

/** The ids of the How it works screen's nodes. The part after [PREFIX] is the id of a section of the shared source. */
internal object HowItWorksNodeIds {
    const val SCREEN = "howitworks"
    const val BACKGROUND = "howitworks.background"
    const val TITLE = "howitworks.title"
    const val PREFIX = "howitworks.item"

    /** The gap over the heading of the section [id]. */
    fun gapOver(id: String): String = "$PREFIX.$id.gap.over"

    /** The heading of the section [id]. */
    fun heading(id: String): String = "$PREFIX.$id.heading"

    /** The gap between the heading of the section [id] and its first paragraph. */
    fun gapUnder(id: String): String = "$PREFIX.$id.gap.under"

    /** The paragraph [n] of the section [id], counted from 0. */
    fun why(id: String, n: Int = 0): String = if (n == 0) "$PREFIX.$id.why" else "$PREFIX.$id.why.$n"

    /** The gap over the paragraph [n] of the section [id], for every paragraph after the first. */
    fun gapWhy(id: String, n: Int): String = "$PREFIX.$id.gap.why.$n"

    /** The gap over the picture of the section [id]. */
    fun gapPicture(id: String): String = "$PREFIX.$id.gap.picture"

    /** The empty slot the host puts the picture of the section [id] in. */
    fun picture(id: String): String = "$PREFIX.$id.picture"
}
