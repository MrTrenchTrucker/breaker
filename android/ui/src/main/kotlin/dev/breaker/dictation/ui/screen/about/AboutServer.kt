package dev.breaker.dictation.ui.screen.about

/**
 * What the About screen knows about the server, as the app handed it in.
 *
 * [address] null or blank draws no address row. [connected] null says the state is being asked. [version] null or
 * blank draws no version row.
 */
internal data class AboutServer(val address: String?, val connected: Boolean?, val version: String?)
