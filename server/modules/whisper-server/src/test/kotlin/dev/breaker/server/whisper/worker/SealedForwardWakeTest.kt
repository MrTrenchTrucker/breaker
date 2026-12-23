package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The wake of the sealed forward. Every wait of the loop goes to a pause that holds it until the
// test lets it go, so a next wait that shows up without a release comes from a wake.
internal class SealedForwardWakeTest : TempDatabaseTest() {

    private val startMs = 1_800_000_000_000L
    private val retryMs = 30_000L
    private val normal: Duration = Duration.ofMillis(retryMs)
    private val long: Duration = Duration.ofMillis(retryMs * 2)

    private class Wait(val duration: Duration) {
        val release = CompletableDeferred<Unit>()
        var cancelled = false
    }

    private class HeldPause : Pause {
        val entered = Channel<Wait>(Channel.UNLIMITED)

        override suspend fun pause(duration: Duration) {
            val wait = Wait(duration)
            entered.trySend(wait)
            try {
                wait.release.await()
            } catch (cancel: CancellationException) {
                wait.cancelled = true
                throw cancel
            }
        }

        suspend fun next(): Wait = withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { entered.receive() }

        // A bounded look for a wait that must not come.
        suspend fun none(): Wait? = withTimeoutOrNull(QUIET_MS) { entered.receive() }
    }

    private fun loopOver(
        temp: TempDatabase,
        handOff: SealedHandOff,
        pause: Pause,
        nowMs: () -> Long = { startMs },
    ): SealedForwardLoop = SealedForwardLoop(SealedOutbox(temp.db), handOff, nowMs, 86_400_000L, retryMs, pause, { _ -> })

    private suspend fun stop(job: Job) {
        withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { job.cancelAndJoin() }
    }

    @Test
    fun `a wake ends the normal wait at once, the new row goes out and the cut timer is cancelled`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val handOff = ScriptedHandOff(emptyList())
        val pause = HeldPause()
        val loop = loopOver(temp, handOff, pause)
        val job = launch { loop.run() }
        val first = pause.next()
        assertEquals("whisper-server: the normal wait", normal, first.duration)

        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), startMs)
        loop.wake()
        val second = pause.next()

        assertEquals("whisper-server: the row went out on the wake", 1, handOff.sent.size)
        assertTrue("whisper-server: the cut timer is cancelled", first.cancelled)
        assertEquals("whisper-server: the loop waits the normal time again", normal, second.duration)
        assertNull("whisper-server: one wake cuts one wait", pause.none())
        stop(job)
    }

    @Test
    fun `a wait that ends by itself starts the next pass`() = WorkerFixtures.runBounded {
        val pause = HeldPause()
        val job = launch { loopOver(openTemp(), ScriptedHandOff(emptyList()), pause).run() }
        pause.next().release.complete(Unit)
        assertEquals("whisper-server: the next wait", normal, pause.next().duration)
        stop(job)
    }

    @Test
    fun `many wakes during a pass are kept and cut one normal wait`() = WorkerFixtures.runBounded {
        val temp = openTemp()
        val pause = HeldPause()
        var loop: SealedForwardLoop? = null
        val handOff = object : SealedHandOff {
            override suspend fun send(copy: SealedCopy): HandOffAnswer {
                repeat(3) { loop?.wake() }
                return HandOffAnswer.DELIVERED
            }
        }
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), startMs)
        val made = loopOver(temp, handOff, pause)
        loop = made
        val job = launch { made.run() }

        val first = pause.next()
        val second = pause.next()

        assertTrue("whisper-server: the kept wake cut the first wait", first.cancelled)
        assertEquals("whisper-server: the second wait is normal", normal, second.duration)
        assertNull("whisper-server: many wakes count as one", pause.none())
        stop(job)
    }

    private fun longWaitKeepsTheWake(answer: HandOffAnswer) = WorkerFixtures.runBounded {
        val temp = openTemp()
        val pause = HeldPause()
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), startMs)
        val loop = loopOver(temp, ScriptedHandOff(listOf(answer)), pause)
        val job = launch { loop.run() }
        val first = pause.next()
        assertEquals("whisper-server: the longer wait after $answer", long, first.duration)

        loop.wake()
        assertNull("whisper-server: a wake must not cut the wait after $answer", pause.none())
        assertTrue("whisper-server: the longer wait runs on", !first.cancelled)

        first.release.complete(Unit)
        val second = pause.next()
        assertEquals("whisper-server: a clean pass follows", normal, second.duration)
        pause.next()
        assertTrue("whisper-server: the kept wake cut the next normal wait", second.cancelled)
        stop(job)
    }

    @Test
    fun `a wake does not shorten the wait after an unavailable intake and is kept`() =
        longWaitKeepsTheWake(HandOffAnswer.UNAVAILABLE)

    @Test
    fun `a wake does not shorten the wait after a refused key and is kept`() =
        longWaitKeepsTheWake(HandOffAnswer.BAD_KEY)

    @Test
    fun `a wake does not shorten the wait after a store failure and is kept`() = WorkerFixtures.runBounded {
        val pause = HeldPause()
        var failing = true
        val loop = loopOver(openTemp(), ScriptedHandOff(emptyList()), pause) {
            if (failing) throw IllegalStateException("store") else startMs
        }
        val job = launch { loop.run() }
        val first = pause.next()
        assertEquals("whisper-server: the wait after a failed pass", normal, first.duration)

        loop.wake()
        assertNull("whisper-server: a wake must not cut the wait after a failed pass", pause.none())

        failing = false
        first.release.complete(Unit)
        val second = pause.next()
        pause.next()
        assertTrue("whisper-server: the kept wake cut the next normal wait", second.cancelled)
        stop(job)
    }

    @Test
    fun `a cancel during a normal wait ends the loop and its timer`() = WorkerFixtures.runBounded {
        val pause = HeldPause()
        val job = launch { loopOver(openTemp(), ScriptedHandOff(emptyList()), pause).run() }
        val first = pause.next()

        stop(job)

        assertTrue("whisper-server: the loop is cancelled", job.isCancelled)
        assertTrue("whisper-server: the timer is cancelled", first.cancelled)
        assertNull("whisper-server: nothing waits after the cancel", pause.none())
    }

    @Test
    fun `main hands the wake of the forward to the queue worker`() {
        val code = File("src/main/kotlin/dev/breaker/server/whisper/WhisperServer.kt").readText()
            .lines().filter { !it.trim().startsWith("//") }.joinToString("\n")
        val main = code.substring(code.indexOf("fun main()"))
        assertTrue(
            "whisper-server: main must wire the queue worker to the wake of the forward",
            main.contains("onSealedCopyStored = sealedForwardLoop::wake"),
        )
    }

    private companion object {
        const val QUIET_MS: Long = 300L
    }
}
