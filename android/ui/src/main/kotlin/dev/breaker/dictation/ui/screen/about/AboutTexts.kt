package dev.breaker.dictation.ui.screen.about

import dev.breaker.shared.infopages.AboutLayout

/** The words that only the app's About screen has, in plain ASCII. The words it shares with the website are in [AboutLayout]. */
internal object AboutTexts {
    /** The screen's title. */
    const val TITLE = "About"

    /**
     * The version line for the installed build: "App version: <name> (<code>)". Null when the name is missing or
     * blank or the code is missing, so the screen draws no line rather than a blank or the word null.
     */
    fun versionLine(name: String?, code: Long?): String? =
        if (name.isNullOrBlank() || code == null) null else "${AboutLayout.APP_VERSION_LABEL}: $name ($code)"

    /** The sentence while a check is in progress. */
    const val CHECKING = "Checking for updates..."

    /** The sentence when a check finished and nothing is offered. */
    const val UP_TO_DATE = "Breaker is up to date."

    /** The sentence when a check offered a build. */
    const val OFFERED = "An update is available."

    /** The sentence while an install is in progress. */
    const val INSTALLING = "Installing the update..."

    /** The sentence when the last action failed. */
    const val FAILED = "That did not work. Try again."

    /** The sentence when the system installer refused the install, so the person taps Install update again. */
    const val REFUSED = "The update could not be installed. Tap Install update to try again."

    /** The sentence when the user's server has another copy of the speech model, [mb] megabytes large. */
    fun modelUpdate(mb: Int): String = "A newer copy of this model is on your server ($mb MB)"

    /** The same for the model of the voice phrases. */
    fun phrasesUpdate(mb: Int): String = "A newer copy of the voice phrases model is on your server ($mb MB)"

    /** The button under each of the two sentences. */
    const val UPDATE_MODEL = "Update model"

    /** The sentence when a link was tapped and the phone has no app for web pages. */
    const val LINK_FAILED = "No app on this phone can open the link."
}
