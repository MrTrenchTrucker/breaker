package dev.breaker.dictation.wiring

import java.util.concurrent.atomic.AtomicReference

/**
 * The one callback the clear of the voice training data runs first. The training screens register it when they
 * build their session, so a running take ends and the held parts are dropped before the folder and the model go.
 *
 * This is process-wide state, on purpose. BreakerApp is at its line cap and the two calls that clear the training
 * data there are pinned text, so the session cannot be handed to the clear directly. Only one callback is held:
 * setting a new one replaces the last. Tests reset it with [reset] in their set-up and tear-down.
 */
internal object TrainingClearHook {
    private val callback: AtomicReference<(() -> Unit)?> = AtomicReference(null)

    /** Holds [action] for the next [fire], or clears the hold when it is null. */
    fun set(action: (() -> Unit)?) {
        callback.set(action)
    }

    /** Runs the held callback. Does nothing when none is held. The callback stays held. */
    fun fire() {
        callback.get()?.invoke()
    }

    /** Drops the held callback. For tests. */
    fun reset() {
        callback.set(null)
    }
}
