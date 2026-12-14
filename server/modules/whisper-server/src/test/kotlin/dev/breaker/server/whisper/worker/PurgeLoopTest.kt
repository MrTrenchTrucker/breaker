package dev.breaker.server.whisper.worker

import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The purge loop purges at once, then once after every pause of [PurgeLoop.INTERVAL]; a purge that
 * throws is only a missed tick, never the end of the loop; a cancel stops it. Every wait here is a
 * signal: the pause is a recorder that blocks on a gate, never a clock.
 */
internal class PurgeLoopTest {

    /** Lets the loop run [ticks] pauses, then holds the next pause until the test cancels the loop. */
    private class GatedPause(private val ticks: Int) : Pause {
        val durations = ArrayList<Duration>()
        val held = CompletableDeferred<Unit>()

        override suspend fun pause(duration: Duration) {
            durations.add(duration)
            if (durations.size > ticks) {
                held.complete(Unit)
                awaitCancellation()
            }
        }
    }

    @Test
    fun `it purges at start and once after every interval`() = runBlocking {
        var purges = 0
        val pause = GatedPause(ticks = 2)
        val loop = PurgeLoop(purge = { purges += 1; 0 }, pause = pause)

        val job = launch { loop.run() }
        withTimeout(SAFETY_NET_MS) { pause.held.await() }
        job.cancel()
        job.join()

        assertEquals("whisper-server: the loop must purge at start and after each of the two passed pauses", 3, purges)
        assertEquals(
            "whisper-server: every pause must be the fixed purge interval",
            List(3) { PurgeLoop.INTERVAL },
            pause.durations,
        )
        assertEquals("whisper-server: the purge interval is 60 s", Duration.ofSeconds(60), PurgeLoop.INTERVAL)
    }

    @Test
    fun `a purge that throws does not end the loop`() = runBlocking {
        var purges = 0
        val pause = GatedPause(ticks = 2)
        val loop = PurgeLoop(
            purge = {
                purges += 1
                if (purges == 1) throw java.sql.SQLException("database is locked")
                0
            },
            pause = pause,
        )

        val job = launch { loop.run() }
        withTimeout(SAFETY_NET_MS) { pause.held.await() }
        job.cancel()
        job.join()

        assertEquals("whisper-server: a failed purge must be retried on the next tick", 3, purges)
    }

    @Test
    fun `a cancellation from inside the purge while the loop is still active is only a missed tick`() = runBlocking {
        var purges = 0
        val pause = GatedPause(ticks = 1)
        val loop = PurgeLoop(
            purge = {
                purges += 1
                if (purges == 1) throw CancellationException("a timeout inside the store call")
                0
            },
            pause = pause,
        )

        val job = launch { loop.run() }
        withTimeout(SAFETY_NET_MS) { pause.held.await() }
        job.cancel()
        job.join()

        assertEquals("whisper-server: the loop must go on after a foreign cancellation", 2, purges)
    }

    @Test
    fun `a cancel during the purge stops the loop`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var purges = 0
        val loop = PurgeLoop(
            purge = {
                purges += 1
                entered.complete(Unit)
                awaitCancellation()
            },
            pause = GatedPause(ticks = 100),
        )

        val job = launch(start = CoroutineStart.UNDISPATCHED) { loop.run() }
        withTimeout(SAFETY_NET_MS) { entered.await() }
        job.cancel()
        withTimeout(SAFETY_NET_MS) { job.join() }

        assertTrue("whisper-server: the loop must be cancelled", job.isCancelled)
        assertEquals("whisper-server: a cancelled loop must not purge again", 1, purges)
    }

    @Test
    fun `a failed purge is logged once with the class name only and the loop goes on`() = runBlocking {
        var purges = 0
        val logLines = ArrayList<String>()
        val pause = GatedPause(ticks = 2)
        val loop = PurgeLoop(
            purge = {
                purges += 1
                if (purges == 1) throw java.sql.SQLException("secret path /x/key")
                0
            },
            pause = pause,
            log = { logLines.add(it) },
        )

        val job = launch { loop.run() }
        withTimeout(SAFETY_NET_MS) { pause.held.await() }
        job.cancel()
        job.join()

        assertEquals("whisper-server: a failed purge must be retried on the next tick", 3, purges)
        assertEquals("whisper-server: exactly one log line for the failed purge", 1, logLines.size)
        val line = logLines[0]
        assertTrue("whisper-server: log line contains the exception class name: $line", line.contains("SQLException"))
        assertTrue("whisper-server: log line does NOT contain the exception message: $line", !line.contains("secret"))
        assertTrue("whisper-server: log line does NOT contain the path: $line", !line.contains("/x/key"))
    }

    @Test
    fun `a cancel of the loop is not logged as a failed purge`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var purges = 0
        val logLines = ArrayList<String>()
        val loop = PurgeLoop(
            purge = {
                purges += 1
                entered.complete(Unit)
                awaitCancellation()
            },
            pause = GatedPause(ticks = 100),
            log = { logLines.add(it) },
        )

        val job = launch(start = CoroutineStart.UNDISPATCHED) { loop.run() }
        withTimeout(SAFETY_NET_MS) { entered.await() }
        job.cancel()
        withTimeout(SAFETY_NET_MS) { job.join() }

        assertTrue("whisper-server: the loop must be cancelled", job.isCancelled)
        assertEquals("whisper-server: a cancelled loop must not purge again", 1, purges)
        assertTrue("whisper-server: no log line for a real cancel", logLines.isEmpty())
    }

    private companion object {
        /** A generous safety net, never the thing measured. */
        const val SAFETY_NET_MS = 10_000L
    }
}
