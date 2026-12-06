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



    /** True when [block] was handed to the background; a background that refuses is not an exception here. */
    fun submit(block: () -> Unit): Boolean =
        try {
            background.submit(block)
            true
        } catch (e: Exception) {
            false
        }

}
