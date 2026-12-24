package dev.breaker.dictation.core.model

/** The server wait of Auto mode for a clip of no length, in seconds: the default, and the bounds it is checked against. */
const val DEFAULT_SERVER_WAIT_SECONDS: Int = 10
const val MIN_SERVER_WAIT_SECONDS: Int = 3
const val MAX_SERVER_WAIT_SECONDS: Int = 60

/** The longest server wait of one attempt in milliseconds, however long the clip: five minutes. */
const val MAX_SERVER_WAIT_MS: Long = 300_000L

/**
 * The server wait of one attempt in milliseconds: [waitSeconds] plus the length of the clip, never more than
 * [MAX_SERVER_WAIT_MS]. A negative clip counts as zero. The engine ends an attempt by this value and the app counts
 * the phone's time after a failed attempt from it, so both call this function.
 */
fun serverWaitMs(waitSeconds: Int, clipMs: Long): Long =
    minOf(waitSeconds * 1_000L + clipMs.coerceIn(0L, MAX_SERVER_WAIT_MS), MAX_SERVER_WAIT_MS)

/**
 * How a dictation picks an engine.
 *
 * `AUTO` is the server-primary default: ask whether the Local Server is
 * reachable, transcribe there when it is and on the phone when it is not.
 * `LOCAL` stays on the phone even when the server is reachable, and `SERVER`
 * stays on the server and fails loudly rather than dropping to the phone.
 */
enum class SttMode { AUTO, LOCAL, SERVER }

/**
 * The user's theme preference, as the domain sees it.
 *
 * `SYSTEM` follows the phone's dark mode; `LIGHT` and `DARK` override it.
 */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The shake-to-wake choice, as the domain sees it.
 *
 * `ALWAYS` brings the tile back on every shake (today's on behaviour).
 * `KEYBOARD_ONLY` brings it back only while the keyboard is up.
 * `OFF` ignores shakes entirely (today's off behaviour).
 */
enum class WakeGestureMode { ALWAYS, KEYBOARD_ONLY, OFF }

/**
 * When the spoken wake and send phrases are heard, as the domain sees it.
 *
 * `ALWAYS` hears them whenever wake listening is armed.
 * `KEYBOARD_ONLY` hears the wake phrase only while the keyboard is up.
 */
enum class VoiceListenWhen { ALWAYS, KEYBOARD_ONLY }

/**
 * How readily the spoken phrases are taken as heard, as the domain sees it.
 *
 * `LOW` takes the fewest phrases and is the default. `NORMAL` and `HIGH` take
 * more of what sounds like a phrase.
 */
enum class VoiceSensitivity { LOW, NORMAL, HIGH }

/**
 * Where the floating tile sits, as fractions of the screen (0f..1f on each
 * axis). Fractions rather than pixels so a saved position survives a change of
 * display size or density.
 */
data class TilePosition(val x: Float, val y: Float) {
    init {
        require(x in 0f..1f) { "tile x must be a screen fraction in 0..1: $x" }
        require(y in 0f..1f) { "tile y must be a screen fraction in 0..1: $y" }
    }
}

/**
 * The user's settings, as the domain sees them.
 *
 * [apiKeyRef] is a *reference* to a credential held elsewhere (the platform
 * keeps it in its keystore), never the credential itself, so this value can be
 * logged, compared and persisted without leaking anything secret.
 *
 * [formattingEnabled] turns transcript formatting on or off, whichever engine
 * transcribed. Off means the text is committed exactly as it was dictated. On
 * does not decide where formatting runs: an on-device dictation is never
 * formatted by a cloud service, whatever this says.
 *
 * [microphoneAsked] records whether the system microphone prompt was shown
 * once. It is bookkeeping for the set-up walk-through, not a user setting: the
 * Settings screen never shows it, and no Settings control changes it.
 *
 * [wakeListening] is the Voice control switch: on, the wake phrase is heard while Breaker is armed and idle and the
 * send phrase ("and I'm gone") during a take; off, neither phrase is heard and touch is the only way (F10, ARCHITECTURE
 * section 8). It is off by default on a fresh install and in a file written before it existed. The app reads it for
 * idle wake listening (ADR-056) and at each take and each report of the spoken send.
 *
 * Defaults match the documented behaviour: server-primary routing, the small
 * on-device model, the model preloaded so a wake phrase can start a dictation
 * within a second, formatting on, the theme following the phone
 * ([ThemeMode.SYSTEM]), the tile centred, and the microphone prompt not yet shown.
 *
 * [serverUrl] is entry 1 of [serverAddresses]: it stays a stored field so every
 * existing reader and every positional construction is unchanged, and the codec
 * keeps the two equal on write. [serverAddresses] is the ordered list (1-3)
 * whose order is probe priority; [serverLastGood] is the address that answered
 * most recently, written by the probe thread and read as the start value before
 * the first probe finishes. Both default to empty, which is the blank install.
 *
 * The two address fields may not disagree: when the list is not empty its first
 * entry IS [serverUrl], and the init block refuses any construction that says
 * otherwise. Without that, a writer that set only `serverUrl` would have the
 * edit silently dropped by the codec, which prefers the list.
 */
data class AppSettings(
    val mode: SttMode = SttMode.AUTO,
    val modelSize: String = "small",
    val serverUrl: String = "",
    val apiKeyRef: String? = null,
    val wakeGestureMode: WakeGestureMode = WakeGestureMode.ALWAYS,
    val tilePosition: TilePosition = TilePosition(0.5f, 0.5f),
    val language: String = "en",
    val preloadModel: Boolean = true,
    val formattingEnabled: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val microphoneAsked: Boolean = false,
    /** The ordered server addresses, entry 1 first; [serverUrl] is entry 1. */
    val serverAddresses: List<String> = listOf(),
    /** The address that answered last, or blank when none has. */
    val serverLastGood: String = "",
    /** epoch milliseconds of the account reset date this device has shown; 0 when none */
    val accountResetShownMillis: Long = 0L,
    /** epoch milliseconds of the keys-changed date this device has shown; 0 when none */
    val keysChangedShownMillis: Long = 0L,
    /** Voice control: the wake and send phrases are heard only when on; off by default. */
    val wakeListening: Boolean = false,
    /** Seconds Auto mode waits on the server before the phone takes over; 3..60, default 10. */
    val serverWaitSeconds: Int = DEFAULT_SERVER_WAIT_SECONDS,
    /** When the spoken phrases are heard: anywhere, or only while the keyboard is up; ALWAYS by default. */
    val voiceListenWhen: VoiceListenWhen = VoiceListenWhen.ALWAYS,
    /** How readily the spoken phrases are taken as heard; LOW by default. */
    val voiceSensitivity: VoiceSensitivity = VoiceSensitivity.LOW,
) {
    init {
        require(modelSize.isNotBlank()) { "modelSize cannot be blank" }
        require(language.isNotBlank()) { "language cannot be blank" }
        require(serverAddresses.isEmpty() || serverAddresses.first() == serverUrl) {
            "serverUrl must be the first entry of serverAddresses"
        }
        require(serverWaitSeconds in MIN_SERVER_WAIT_SECONDS..MAX_SERVER_WAIT_SECONDS) {
            "serverWaitSeconds must be between $MIN_SERVER_WAIT_SECONDS and $MAX_SERVER_WAIT_SECONDS"
        }
    }

    /** The list to store, entry 1 first. A caller with only [serverUrl] set is the one-entry list. */
    fun serverAddressList(): List<String> =
        serverAddresses.ifEmpty { listOfNotNull(serverUrl.takeIf { it.isNotBlank() }) }

    /** True when a server address has been configured at all. */
    val hasServerUrl: Boolean
        get() = serverUrl.isNotBlank()
}
