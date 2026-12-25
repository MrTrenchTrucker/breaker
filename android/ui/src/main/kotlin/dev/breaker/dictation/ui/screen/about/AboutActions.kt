package dev.breaker.dictation.ui.screen.about

import dev.breaker.shared.infopages.AboutLayout

/** The action names a [dev.breaker.dictation.ui.screen.ScreenIntent.About] may carry. */
internal object AboutActions {
    /** Ask the updater whether a newer build exists. */
    const val CHECK = "CHECK"

    /** Install the build the last check offered. */
    const val INSTALL = "INSTALL"

    /** Update the speech model in use from the user's server. */
    const val UPDATE_MODEL = "UPDATE_MODEL"

    /** Update the model of the voice phrases from the user's server. */
    const val UPDATE_PHRASES = "UPDATE_PHRASES"

    /** Open or close the list of licence files. */
    const val LICENCES = "LICENCES"

    private const val OPEN = "OPEN:"

    /** Show or hide the text of the licence file [file]. */
    fun licence(file: String): String = "LICENCE:$file"

    /** Whether [action] is a tap on the button or on a row of the licences. */
    fun isLicence(action: String): Boolean = action == LICENCES || action.startsWith(licence(""))

    /** Open the web page at [url]. */
    fun open(url: String): String = "$OPEN$url"

    /** The address [action] asks to open, or null when it is not such an action. */
    fun linkIn(action: String): String? = if (action.startsWith(OPEN)) action.removePrefix(OPEN) else null

    /** Whether [url] is one of the two pages About leads to. No other address is ever handed to the phone. */
    fun isKnownLink(url: String): Boolean = url == AboutLayout.REPO_URL || url == AboutLayout.ISSUES_URL
}
