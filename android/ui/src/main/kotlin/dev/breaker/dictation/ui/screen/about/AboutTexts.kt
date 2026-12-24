package dev.breaker.dictation.ui.screen.about

/** The words the About screen shows, in plain ASCII. */
internal object AboutTexts {
    /** The screen's title. */
    const val TITLE = "About"

    /**
     * The version line for the installed build: "Version <name> (<code>)". Null when the name is missing or blank
     * or the code is missing, so the screen draws no line rather than a blank or the word null.
     */
    fun versionLine(name: String?, code: Long?): String? =
        if (name.isNullOrBlank() || code == null) null else "Version $name ($code)"

    /** The row that asks the updater whether a newer build exists. */
    const val CHECK_LABEL = "Check for updates"

    /** The row that installs the build the last check offered. */
    const val INSTALL = "Install update"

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

    /** The server's state when it answers. */
    const val SERVER_CONNECTED = "Connected"

    /** The server's state when no address answers. */
    const val SERVER_NOT_CONNECTED = "Not connected"

    /** The server's state while it is being asked. */
    const val SERVER_CHECKING = "Checking the connection..."

    /** The line that names the server's address. */
    fun serverAddress(address: String): String = "Server address: $address"

    /** The line that names the server's version. */
    fun serverVersion(version: String): String = "Server version: $version"

    /** The button that opens and closes the list of licence files. */
    const val LICENCES_LABEL = "Open source licenses"

    /** What stands in place of a licence file that cannot be read. */
    const val LICENCE_UNREADABLE = "This license could not be read."

    /** The sentence when the system installer refused the install, so the person taps Install update again. */
    const val REFUSED = "The update could not be installed. Tap Install update to try again."
}
