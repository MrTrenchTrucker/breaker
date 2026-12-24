package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode

/**
 * The record gate of the two tap gates (the tile and the Home mic): whether a take may begin, and the
 * sentence a refused begin shows (issue #718, ADR-054).
 *
 * - Local mode needs the phone model, exactly as before (N8: no model, no take, a clear sentence).
 * - Server mode needs a server address. With the phone model the take goes ahead; with no phone model it goes
 *   ahead only when a server take can plausibly succeed (see below), and is refused otherwise.
 * - Auto mode needs the phone model, OR an address with a server take that can plausibly succeed.
 *
 * A server take can plausibly succeed when the connection check answered "up" inside its time to live AND the
 * user is signed in. An unknown, stale or "down" answer is not enough, so a take that could only be lost is
 * refused up front, with the same sentence as a take with no model. Such a refusal asks [onRefused] for a
 * fresh check, so the next tap sees a new answer.
 *
 * Every reader is a cache read; nothing here dials, so it may be asked on the main thread. A reader that
 * throws answers on the safe side: no model, Local mode, no address, no recent answer, not signed in. Nothing
 * is thrown.
 *
 * @param model whether the selected phone model is installed and unpacked.
 * @param mode the routing mode the settings hold, read on every ask.
 * @param serverAddressSet whether an effective server address is set.
 * @param serverAnsweredUp whether the cached check of that address says "up" inside its time to live.
 * @param signedIn whether a session is held in memory (a cache read, never the stored file).
 * @param onRefused asks for a fresh check off the main thread; called when a no-model take is refused.
 */
class RecordReady(
    private val model: ModelReady,
    private val mode: () -> SttMode,
    private val serverAddressSet: () -> Boolean,
    private val serverAnsweredUp: () -> Boolean,
    private val signedIn: () -> Boolean,
    private val onRefused: () -> Unit = {},
) : ModelReady {
    override fun isReady(): Boolean = refusal() == null

    override fun refusal(): String? {
        val hasModel: Boolean = ask(false) { model.isReady() }
        val hasAddress: Boolean = ask(false) { serverAddressSet() }
        val serverTakeMayStart: Boolean = ask(false) { serverAnsweredUp() } && ask(false) { signedIn() }
        return when (ask(SttMode.LOCAL) { mode() }) {
            SttMode.LOCAL -> if (hasModel) null else ModelSentences.NO_MODEL
            SttMode.SERVER -> when {
                !hasAddress -> ModelSentences.NO_SERVER_ADDRESS
                hasModel || serverTakeMayStart -> null
                else -> refuseNoModel()
            }
            SttMode.AUTO -> if (hasModel || (hasAddress && serverTakeMayStart)) null else refuseNoModel()
        }
    }

    private fun refuseNoModel(): String {
        ask(Unit) { onRefused() }
        return ModelSentences.NO_MODEL
    }

    /** True in Auto mode when the phone has no model to take over a failed server take. */
    fun noPhoneModelInAuto(): Boolean =
        ask(SttMode.LOCAL) { mode() } == SttMode.AUTO && !ask(false) { model.isReady() }

    /**
     * The one rule that says whether the audio of a failed take is kept for one retry. Server mode keeps it
     * always, because the phone never takes over there. Auto mode keeps it only when the phone has no model to
     * take over. Local mode keeps nothing, because nothing may go from there to the server (N8).
     */
    fun keepsFailedServerTake(): Boolean = when (ask(SttMode.LOCAL) { mode() }) {
        SttMode.SERVER -> true
        SttMode.AUTO -> !ask(false) { model.isReady() }
        SttMode.LOCAL -> false
    }

    private inline fun <T> ask(safe: T, read: () -> T): T =
        try {
            read()
        } catch (e: Exception) {
            safe
        }
}

/**
 * The line a failed take shows. [detail] is the use case's sentence (null for nothing heard). In Auto mode
 * with no phone model ([noPhoneModel]) a server failure gets [ModelSentences.NO_PHONE_MODEL_HINT] after it,
 * and the phone's own no-model answer is said once, as [ModelSentences.SERVER_AND_PHONE_OUT].
 */
internal fun failureLine(detail: String?, error: SttError, noPhoneModel: Boolean): String = when {
    detail == null -> RunnerSentences.NOTHING_HEARD
    !noPhoneModel -> detail
    error == SttError.LOCAL_MODEL_MISSING -> ModelSentences.SERVER_AND_PHONE_OUT
    else -> "$detail ${ModelSentences.NO_PHONE_MODEL_HINT}"
}
