package dev.breaker.dictation.ui.screen.home

/**
 * The sentences the home screen may show for service status (ADR-044).
 *
 * [ALL_UP], [TRANSCRIPTION_DOWN] and [SERVER_UNREACHABLE] are the project owner's
 * own words, typed in ADR-044, so they are the one place the home screen's banned
 * word appears: the line is about services and the words are the point.
 * `ServiceStatusTextsTest` allows exactly these three whole sentences; the others
 * do without the word.
 */
internal object ServiceStatusTexts {

    /** The line when every listed service is up. */
    const val ALL_UP = "All services are up." // service_status_all_up

    /** The line when whisper-server or the speech service behind it is down. */
    const val TRANSCRIPTION_DOWN = "Transcription is down." // service_status_transcription_down

    /** The line when another service is down and its name may not be shown. */
    const val PART_DOWN = "A part of the server is down." // service_status_part_down

    /** The line when sync-api is down, or the container cannot be reached at all. */
    const val SERVER_UNREACHABLE = "Server not reachable." // service_status_server_unreachable

    /** The line when another service is down. [name] is one that `downNameToShow` let through. */
    fun namedDown(name: String): String = "$name is down." // service_status_named_down
}
