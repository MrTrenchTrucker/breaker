package dev.breaker.dictation.ui.screen.home

/**
 * The one line the home screen may show for service status, as an id.
 *
 * The decision returns one of these and never a sentence: the caller reads the
 * words from `ServiceStatusTexts`, so the words live in one place only.
 * [NONE] means no line at all.
 */
internal enum class ServiceStatusSentence {

    /** No line: the app did not ask, or the reply lists nothing to report. */
    NONE,

    /** Every listed service is up. */
    ALL_UP,

    /** whisper-server or the speech service behind it is down. */
    TRANSCRIPTION_DOWN,

    /** Another listed service is down. [downNameToShow] answers its name. */
    OTHER_DOWN,

    /** sync-api is down, or the container could not be reached. */
    SERVER_UNREACHABLE,
}

/** One service in a status reply: its name and whether it is up. */
internal data class ServiceStatusEntry(val name: String, val up: Boolean)

/**
 * The service-status decision, pure: a reply, a failure and whether the app
 * asked, in; one sentence id out.
 *
 * [reply] is the answer from `GET /v1/status`, or null when there is none.
 * [failed] says the ask itself failed: unreachable, oversize and unparseable
 * are one failure input, as ADR-044 rules. [asked] says
 * the caller asked at all; sync off, signed out or no server address means not
 * asked, and the caller decides that.
 *
 * `sync-api` down is the server line. `whisper-server` or `speech-service` down
 * is the transcription line. Any other listed service that is down is the other
 * line, so the all-up line never hides one. With several down the worst wins, in
 * that order. An empty list is no line. A failure is the server line. Not asked
 * is no line.
 */
internal fun decideServiceStatus(
    reply: List<ServiceStatusEntry>?,
    failed: Boolean,
    asked: Boolean,
): ServiceStatusSentence = when {
    !asked -> ServiceStatusSentence.NONE
    failed -> ServiceStatusSentence.SERVER_UNREACHABLE
    reply == null -> ServiceStatusSentence.SERVER_UNREACHABLE
    reply.isEmpty() -> ServiceStatusSentence.NONE
    else -> statusOf(reply)
}

/**
 * The name the other line shows: the first service of [reply] that is down and
 * whose name may be drawn, or null when none may. The name is the server's text,
 * so only a short plain word passes, by the rule the admin page's banner has:
 * letters, digits and dashes, at most 40. Nothing else can put a second
 * sentence, a link or a hidden character on the screen.
 */
internal fun downNameToShow(reply: List<ServiceStatusEntry>): String? =
    reply.firstOrNull { !it.up && SHOWN_NAME.matches(it.name) }?.name

/** The mapping of one reply that lists at least one service. */
private fun statusOf(reply: List<ServiceStatusEntry>): ServiceStatusSentence {
    val transcriptionDown = reply.any { it.name in TRANSCRIPTION && !it.up }
    val syncDown = reply.any { it.name == SYNC_API && !it.up }
    return when {
        syncDown -> ServiceStatusSentence.SERVER_UNREACHABLE
        transcriptionDown -> ServiceStatusSentence.TRANSCRIPTION_DOWN
        reply.any { !it.up } -> ServiceStatusSentence.OTHER_DOWN
        else -> ServiceStatusSentence.ALL_UP
    }
}

private const val SYNC_API = "sync-api"
private val TRANSCRIPTION = setOf("whisper-server", "speech-service")
private val SHOWN_NAME = Regex("[A-Za-z0-9-]{1,40}")
