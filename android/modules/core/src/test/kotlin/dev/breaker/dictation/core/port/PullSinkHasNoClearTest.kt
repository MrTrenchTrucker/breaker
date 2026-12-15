package dev.breaker.dictation.core.port

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The pull port carries two calls and no way to clear or prune: a full list removes nothing, and the
 * one clear-everything path lives on the history store, outside this port, for the account change.
 */
class PullSinkHasNoClearTest {
    @Test
    fun `the port holds exactly the two calls a pull needs`() {
        assertEquals(
            setOf("applyRemoteDelete", "applyRemoteRow"),
            PullSink::class.java.methods.map { it.name }.toSet(),
        )
    }
}
