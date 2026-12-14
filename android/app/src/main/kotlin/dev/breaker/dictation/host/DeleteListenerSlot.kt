package dev.breaker.dictation.host

/**
 * The one listener of model deletes. Its owner sets it and clears it; a delete answers whatever is set at the
 * time of the answer, and nothing once it is cleared, so no view or activity is kept after its owner lets go.
 */
internal class DeleteListenerSlot {
    private var listener: ((Boolean) -> Unit)? = null

    /** Replaces the listener; null clears it. */
    fun set(next: ((Boolean) -> Unit)?) {
        listener = next
    }

    /** Answers the listener, when one is set, with whether the model's files were removed. */
    fun answer(removed: Boolean) {
        listener?.invoke(removed)
    }
}
