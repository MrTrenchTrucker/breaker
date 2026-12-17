package dev.breaker.server.whisper.worker

import java.sql.SQLException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

// The one line a failed purge writes is pinned by its exact text: the fixed words, one space, and the
// exception class name in parentheses. The exception message here holds a path, so a line that copied the
// message would also fail the exact comparison.
internal class PurgeLoopFailureTextTest {

    private val safetyNetMs = 10_000L

    @Test
    fun `a failed purge logs exactly the fixed words and the exception class name`() = runBlocking {
        val lines = ArrayList<String>()
        val held = CompletableDeferred<Unit>()
        val loop = PurgeLoop(
            purge = { throw SQLException("secret path /x/key") },
            pause = Pause {
                held.complete(Unit)
                awaitCancellation()
            },
            log = { lines.add(it) },
        )

        val job = launch { loop.run() }
        withTimeout(safetyNetMs) { held.await() }
        job.cancel()
        job.join()

        assertEquals(
            "whisper-server: the failed purge must log exactly this text",
            listOf("purge failed (SQLException)"),
            lines,
        )
    }
}
