package dev.breaker.dictation.core.port

/**
 * Answers one question: is the Local Server there right now?
 *
 * Implemented by the transport module, which owns the short timeout and the
 * cache so a dictation never waits on a probe. The domain asks; it does not
 * know how the answer is found.
 */
interface ConnectivityProbe {
    /**
     * True when the Local Server answered. Implementations cache the answer for
     * a short window and can be asked to re-probe on demand.
     */
    fun isServerReachable(): Boolean

    /**
     * Drops the cached answer so the next [isServerReachable] dials again.
     * The domain calls this after a server attempt failed.
     * The default does nothing; a probe with no cache has nothing to drop.
     */
    fun invalidate() {}
}
