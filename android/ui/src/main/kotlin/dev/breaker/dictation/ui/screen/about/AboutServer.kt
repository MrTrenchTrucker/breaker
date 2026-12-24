package dev.breaker.dictation.ui.screen.about

/**
 * What the About screen knows about the server, as the app handed it in.
 *
 * [address] null or blank draws no server line at all. [connected] null says the state is being asked.
 * [version] null or blank draws no version line.
 */
internal data class AboutServer(val address: String?, val connected: Boolean?, val version: String?)
