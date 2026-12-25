package dev.breaker.dictation.ui.screen.about

import dev.breaker.shared.infopages.AboutButton
import dev.breaker.shared.infopages.AboutPart
import java.util.Locale

/** The ids of the About screen's nodes. */
internal object AboutNodeIds {
    const val SCREEN = "about"
    const val BACKGROUND = "about.background"
    const val TITLE = "about.title"

    /** The gap under the title bar. */
    const val GAP_HEAD = "about.gap.head"

    const val SETUP_TITLE = "about.setup.title"
    const val APP_VERSION = "about.setup.app-version"
    const val SERVER_VERSION = "about.setup.server-version"

    /** The row that holds the server's address and the chip that says whether it answers. */
    const val SERVER_ADDRESS = "about.setup.server-address"
    const val SERVER_ADDRESS_TEXT = "about.setup.server-address.text"
    const val SERVER_ADDRESS_STATUS = "about.setup.server-address.status"

    const val CHECK = "about.check"
    const val INSTALL = "about.install"
    const val STATUS = "about.status"

    /** The sentence that the user's server has another copy of the speech model. */
    const val MODEL_UPDATE = "about.setup.model-update"

    /** The same for the model of the voice phrases. */
    const val PHRASES_UPDATE = "about.setup.phrases-update"

    /** The sentence that no app on the phone can open a link. */
    const val LINK_FAILED = "about.link.failed"

    /** The text of the open licence file, or the first piece of a long one. */
    const val LICENCE_TEXT = "about.licence.text"

    /** The id of [part]: of its card, or of its paragraph at [index], where the first has no number. */
    fun part(part: AboutPart, index: Int = 0): String =
        if (index == 0) "about.part.${nameOf(part)}" else "about.part.${nameOf(part)}.$index"

    /** The heading of [part]. */
    fun heading(part: AboutPart): String = "about.part.${nameOf(part)}.heading"

    /** The gap over [part]. */
    fun gap(part: AboutPart): String = "about.gap.${nameOf(part)}"

    /** The gap under the heading of [part]. */
    fun headingGap(part: AboutPart): String = "about.gap.${nameOf(part)}.heading"

    /** The button of the update [id], [MODEL_UPDATE] or [PHRASES_UPDATE]. */
    fun updateButton(id: String): String = "$id.button"

    /** What the app says about the update [id]. */
    fun updateLine(id: String): String = "$id.line"

    fun button(button: AboutButton): String = "about.button.${button.id}"

    /** The gap over [button]. */
    fun buttonGap(button: AboutButton): String = "about.gap.button.${button.id}"

    /** The piece at [index] of a long licence text, from 1 on; the first piece is [LICENCE_TEXT]. */
    fun licencePiece(index: Int): String = "$LICENCE_TEXT.$index"

    /** The row of the licence file at [index], counted from 0. */
    fun licence(index: Int): String = "about.licence.$index"

    /** The readable title in the row of the licence file at [index]. */
    fun licenceTitle(index: Int): String = "about.licence.$index.title"

    /** The line under the row of the licence file at [index], and under its text while that is open. */
    fun licenceLine(index: Int): String = "about.licence.$index.line"

    private fun nameOf(part: AboutPart): String = part.name.lowercase(Locale.ROOT)
}
