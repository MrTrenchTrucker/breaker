package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.DEFAULT_SERVER_WAIT_SECONDS
import dev.breaker.dictation.core.model.MAX_SERVER_WAIT_SECONDS
import dev.breaker.dictation.core.model.MIN_SERVER_WAIT_SECONDS
import dev.breaker.dictation.stt.server.ServerTarget

/**
 * The address and the key of one server request, read together. A session stored for the saved
 * address gives that address (read now) and its bearer. No session, or a session stored for another
 * address (the call returns null), gives the saved address read now and no key, so the engine answers
 * that the key is not set and sends nothing. [addressed] is called exactly once for each call and
 * nothing is kept. Plain JVM-testable.
 */
internal fun serverTargetOf(
    addressed: () -> AddressedSession?,
    savedAddress: () -> String,
    wait: () -> Int = { DEFAULT_SERVER_WAIT_SECONDS },
): ServerTarget {
    val seconds = clampedServerWait(wait())
    val pair: AddressedSession? = addressed()
    return if (pair != null) {
        ServerTarget(pair.base, pair.session.token, seconds)
    } else {
        ServerTarget(savedAddress(), null, seconds)
    }
}

/** The one clamp of the server wait: 3..60 seconds. The engine does not clamp again. */
internal fun clampedServerWait(seconds: Int): Int = seconds.coerceIn(MIN_SERVER_WAIT_SECONDS, MAX_SERVER_WAIT_SECONDS)
