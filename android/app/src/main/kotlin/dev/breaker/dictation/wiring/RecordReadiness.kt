package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode

/**
 * The record gate of the two tap gates (the tile and the Home mic): whether a take may begin, and the
 * sentence a refused begin shows (issue #718, ADR-054).
 *
 * - Local mode needs the phone model, exactly as before (N8: no model, no take, a clear sentence).
 * - Server mode needs only a server address: the take goes to the server and never reads the phone model.
 * - Auto mode needs the phone model, OR an address that the last connection check did not find down. An
 *   unknown answer (a cold or stale cache) lets the take run; the use case then checks on the take worker,
 *   as it always has. An Auto refusal asks [onRefused] for a fresh check, so the next tap sees a new answer.
 *
 * Every reader is a cache read; nothing here dials, so it may be asked on the main thread. A reader that
 * throws answers on the safe side: no model, Local mode, no address, the server down. Nothing is thrown.
 *
 * @param model whether the selected phone model is installed and unpacked.
 * @param mode the routing mode the settings hold, read on every ask.
 * @param serverAddressSet whether an effective server address is set.
 * @param serverSeenDown whether the last cached check of that address found it down (false when unknown).
 * @param onRefused asks for a fresh check off the main thread; called on an Auto refusal only.
 */
class RecordReady(
    private val model: ModelReady,
    private val mode: () -> SttMode,
    private val serverAddressSet: () -> Boolean,
    private val serverSeenDown: () -> Boolean,
    private val onRefused: () -> Unit = {},
) : ModelReady {
    override fun isReady(): Boolean = refusal() == null

    override fun refusal(): String? {
        val hasModel: Boolean = ask(false) { model.isReady() }
        return when (ask(SttMode.LOCAL) { mode() }) {
            SttMode.LOCAL -> if (hasModel) null else ModelSentences.NO_MODEL
            SttMode.SERVER -> if (ask(false) { serverAddressSet() }) null else ModelSentences.NO_SERVER_ADDRESS
            SttMode.AUTO ->
                if (hasModel || (ask(false) { serverAddressSet() } && !ask(true) { serverSeenDown() })) {
                    null
                } else {
                    ask(Unit) { onRefused() }
                    ModelSentences.NO_MODEL
                }
        }
    }

    /** True in Auto mode when the phone has no model to take over a failed server take. */
    fun noPhoneModelInAuto(): Boolean =
        ask(SttMode.LOCAL) { mode() } == SttMode.AUTO && !ask(false) { model.isReady() }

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
