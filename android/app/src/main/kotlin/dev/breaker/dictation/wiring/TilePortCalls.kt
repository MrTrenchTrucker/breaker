package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState

/**
 * The port calls of the tile coordinator that may throw. Each one answers a fixed value when its port throws,
 * so the exception never reaches the caller. Plain Kotlin: it names no Android type.
 */
internal class TilePortCalls(
    private val take: TakePort,
    private val modelReady: ModelReady,
    private val background: Background,
) {
    fun sessionNow(): DictationState =
        try {
            take.sessionState
        } catch (e: Exception) {
            DictationState.IDLE
        }


    /** The sentence a refused begin shows, or null when a take may begin; a gate that throws refuses with the model sentence. */
    fun refusal(): String? =
        try {
            modelReady.refusal()
        } catch (e: Exception) {
            ModelSentences.NO_MODEL
        }



    /** True when the last failed take's audio is kept for a retry; a port that throws answers false. */
    fun keptNow(): Boolean =
        try {
            take.keptState() == KeptState.KEPT
        } catch (e: Exception) {
            false
        }

    /** True when [block] was handed to the background; a background that refuses is not an exception here. */
    fun submit(block: () -> Unit): Boolean =
        try {
            background.submit(block)
            true
        } catch (e: Exception) {
            false
        }

    /** Stops the block running now, then hands [block] over exactly as [submit] does; the answer is submit's. */
    fun interruptThenSubmit(block: () -> Unit): Boolean {
        background.interruptRunning()
        return submit(block)
    }

}
