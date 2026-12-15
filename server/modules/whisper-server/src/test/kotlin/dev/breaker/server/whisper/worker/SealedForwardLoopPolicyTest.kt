package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The policy of the loop across passes: retention, order and batch, the waits after each kind of pass,
 * the hourly service-key alarm, a store failure and a cancel. Every wait is a recorded duration or a signal.
 */
internal class SealedForwardLoopPolicyTest : TempDatabaseTest() {

    private val createdAt = 1_700_000_000_000L
    private val retentionMs = 86_400_000L
    private val retryMs = 30_000L
    private val time = MutableNow(createdAt + 1_000L)
    private val alarmTwoHeld = "sealed forward: sync-api refused the service key; 2 sealed copies held"
    private val alarmOneHeld = "sealed forward: sync-api refused the service key; 1 sealed copies held"

    private fun loopOver(temp: TempDatabase, handOff: SealedHandOff, pause: Pause, lines: MutableList<String>): SealedForwardLoop =
        SealedForwardLoop(SealedOutbox(temp.db), handOff, { time.now() }, retentionMs, retryMs, pause, { lines.add(it) })

    private suspend fun insert(temp: TempDatabase, n: Long, at: Long = createdAt) =
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(n), at)

    private suspend fun remainingIds(temp: TempDatabase): List<String> =
        SealedOutbox(temp.db).oldest(100).map { row -> row.copy.forwardId }

    private fun sentIds(handOff: ScriptedHandOff): List<String> = handOff.sent.map { copy -> copy.forwardId }

    private fun seconds(vararg n: Long): List<Duration> = n.map { Duration.ofSeconds(it) }

    /** Runs [loop] until its pause is held, cancels it, and returns the durations the pauses recorded. */
    private suspend fun CoroutineScope.runUntilHeld(loop: SealedForwardLoop, pause: SealedGatedPause): List<Duration> {
        val job = launch { loop.run() }
        withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { pause.held.await() }
        job.cancel()
        withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { job.join() }
        return pause.durations
    }

    /** A hand-off that never answers: it signals that the call is open, then waits to be cancelled. */
    private class NeverAnswers(private val entered: CompletableDeferred<Unit>) : SealedHandOff {
        override suspend fun send(copy: SealedCopy): HandOffAnswer {
            entered.complete(Unit)
            awaitCancellation()
        }
    }

    @Test
    fun `retention drops the rows at or before the cutoff and keeps the one a millisecond newer`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val cutoff = time.now() - retentionMs
        runBlocking {
            insert(temp, 1L, cutoff - 1L)
            insert(temp, 2L, cutoff)
            insert(temp, 3L, cutoff + 1L)

            val result = loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.UNAVAILABLE)), SealedGatedPause(0), lines).passOnce()

            assertEquals("whisper-server: two rows are dropped by the cutoff", 2, result.dropped)
            assertEquals("whisper-server: only the row a millisecond newer stays", listOf(SealedForwardFixtures.forwardId(3L)), remainingIds(temp))
            assertEquals("whisper-server: the drop is counted", listOf("sealed forward: sent 0, kept 1, dropped 2"), lines)
        }
    }

    @Test
    fun `rows are handed over oldest first, and rows of equal age by forward id`() {
        val temp = openTemp()
        val handOff = ScriptedHandOff(emptyList())
        runBlocking {
            insert(temp, 1L, createdAt + 200L)
            insert(temp, 3L, createdAt + 100L)
            insert(temp, 2L, createdAt + 100L)

            loopOver(temp, handOff, SealedGatedPause(0), ArrayList()).passOnce()

            assertEquals(
                "whisper-server: oldest first, then forward id order for equal creation times",
                listOf(SealedForwardFixtures.forwardId(2L), SealedForwardFixtures.forwardId(3L), SealedForwardFixtures.forwardId(1L)),
                sentIds(handOff),
            )
        }
    }

    @Test
    fun `one pass hands over at most a batch of ten and reports a full batch`() {
        val temp = openTemp()
        runBlocking {
            for (n in 1L..12L) insert(temp, n)

            val result = loopOver(temp, ScriptedHandOff(emptyList()), SealedGatedPause(0), ArrayList()).passOnce()

            assertEquals("whisper-server: a pass sends exactly one batch of ten", 10, result.sent)
            assertTrue("whisper-server: a pass that read a full batch must say so", result.full)
            assertEquals("whisper-server: two rows wait for the next pass", 2, remainingIds(temp).size)
        }
    }

    @Test
    fun `after a full batch that was all delivered the next pass is at once, and after a short one the retry interval`() {
        val temp = openTemp()
        val handOff = ScriptedHandOff(emptyList())
        runBlocking {
            for (n in 1L..12L) insert(temp, n)
            val pause = SealedGatedPause(ticks = 2)

            val durations = runUntilHeld(loopOver(temp, handOff, pause, ArrayList()), pause)

            assertEquals(
                "whisper-server: the first wait is zero, the second is the retry interval",
                listOf(Duration.ZERO, Duration.ofMillis(retryMs)),
                durations.take(2),
            )
            assertEquals("whisper-server: all twelve rows were handed over", 12, handOff.sent.size)
        }
    }

    @Test
    fun `a row kept by an unavailable intake is handed over again with the same forward id`() {
        val temp = openTemp()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.UNAVAILABLE))
        runBlocking {
            insert(temp, 1L)
            val loop = loopOver(temp, handOff, SealedGatedPause(0), ArrayList())

            loop.passOnce()
            loop.passOnce()

            assertEquals(
                "whisper-server: the second hand-off carries the same forward id",
                listOf(SealedForwardFixtures.forwardId(1L), SealedForwardFixtures.forwardId(1L)),
                sentIds(handOff),
            )
            assertEquals("whisper-server: the row is gone once the intake holds it", emptyList<String>(), remainingIds(temp))
        }
    }

    @Test
    fun `an unavailable intake waits 60, 120, 240 and then 240 seconds over five passes in a row`() {
        val temp = openTemp()
        runBlocking {
            insert(temp, 1L)
            val pause = SealedGatedPause(ticks = 5)
            val loop = loopOver(temp, ScriptedHandOff(emptyList(), HandOffAnswer.UNAVAILABLE), pause, ArrayList())

            val durations = runUntilHeld(loop, pause)

            assertEquals("whisper-server: the waits double and stop at eight times the retry interval", seconds(60L, 120L, 240L, 240L, 240L), durations.take(5))
        }
    }

    @Test
    fun `a pass that gets an answer from the intake resets the backoff to the retry interval`() {
        val temp = openTemp()
        runBlocking {
            insert(temp, 1L)
            // Six passes, one row each: four unavailable, one account-full (a clean pass), one unavailable.
            val answers = List(4) { HandOffAnswer.UNAVAILABLE } + HandOffAnswer.ACCOUNT_FULL + HandOffAnswer.UNAVAILABLE
            // Five pauses return; the sixth pause is recorded and then held, so six durations exist.
            val pause = SealedGatedPause(ticks = 5)

            val durations = runUntilHeld(loopOver(temp, ScriptedHandOff(answers), pause, ArrayList()), pause)

            assertEquals(
                "whisper-server: a clean pass resets the backoff, so the unavailable pass after it waits 60 seconds again",
                seconds(60L, 120L, 240L, 240L, 30L, 60L),
                durations.take(6),
            )
        }
    }

    @Test
    fun `a full account waits the retry interval every time and never grows the wait`() {
        val temp = openTemp()
        runBlocking {
            insert(temp, 1L)
            val pause = SealedGatedPause(ticks = 4)
            val loop = loopOver(temp, ScriptedHandOff(emptyList(), HandOffAnswer.ACCOUNT_FULL), pause, ArrayList())

            val durations = runUntilHeld(loop, pause)

            assertEquals(
                "whisper-server: four full-account passes in a row each wait the retry interval",
                List(4) { Duration.ofMillis(retryMs) },
                durations.take(4),
            )
        }
    }

    @Test
    fun `the service-key alarm rings at once, then at most hourly, and again after a real answer ends the episode`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val start = time.now()
        val answers = List(3) { HandOffAnswer.BAD_KEY } + listOf(HandOffAnswer.DELIVERED, HandOffAnswer.DELIVERED, HandOffAnswer.BAD_KEY)
        val loop = loopOver(temp, ScriptedHandOff(answers, HandOffAnswer.BAD_KEY), SealedGatedPause(0), lines)
        runBlocking {
            insert(temp, 1L)
            insert(temp, 2L)

            loop.passOnce()
            assertEquals("whisper-server: the first refusal alarms at once, with two copies held", listOf(alarmTwoHeld), lines)

            time.ms = start + 59L * 60_000L
            loop.passOnce()
            assertEquals("whisper-server: fifty-nine minutes later there is no second alarm", listOf(alarmTwoHeld), lines)

            time.ms = start + 60L * 60_000L
            loop.passOnce()
            assertEquals("whisper-server: an hour after the alarm it alarms again", listOf(alarmTwoHeld, alarmTwoHeld), lines)

            loop.passOnce()
            assertEquals(
                "whisper-server: a delivered pass logs its counts and ends the episode",
                listOf(alarmTwoHeld, alarmTwoHeld, "sealed forward: sent 2, kept 0, dropped 0"),
                lines,
            )

            insert(temp, 3L)
            loop.passOnce()
            assertEquals(
                "whisper-server: a refusal after the episode ended alarms at once, with one copy held",
                listOf(alarmTwoHeld, alarmTwoHeld, "sealed forward: sent 2, kept 0, dropped 0", alarmOneHeld),
                lines,
            )
        }
    }

    @Test
    fun `a store failure is only a missed tick that logs the class name, and the loop goes on`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val pause = SealedGatedPause(ticks = 2)
        val loop = loopOver(temp, ScriptedHandOff(emptyList()), pause, lines)
        temp.db.close()
        runBlocking {
            val job = launch { loop.run() }
            withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { pause.held.await() }

            assertTrue("whisper-server: the loop must still be running after three failed passes", job.isActive)
            job.cancel()
            withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { job.join() }

            assertEquals(
                "whisper-server: each failed pass logs one line with the class name",
                List(3) { "sealed forward pass failed (IllegalStateException)" },
                lines,
            )
            assertEquals("whisper-server: every wait after a missed tick is the retry interval", List(3) { Duration.ofMillis(retryMs) }, pause.durations.take(3))
            assertTrue(
                "whisper-server: the store message must not reach a log line",
                lines.none { line -> line.contains("database is closed") },
            )
        }
    }

    @Test
    fun `a cancel while the hand-off is waiting ends the loop, logs nothing and keeps the row`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val entered = CompletableDeferred<Unit>()
        runBlocking {
            insert(temp, 1L)
            val loop = loopOver(temp, NeverAnswers(entered), SealedGatedPause(0), lines)

            val job = launch { loop.run() }
            withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { entered.await() }
            job.cancel()
            withTimeout(SealedForwardFixtures.SAFETY_NET_MS) { job.join() }

            assertTrue("whisper-server: the loop must be cancelled", job.isCancelled)
            assertEquals("whisper-server: the row in flight stays in the outbox", listOf(SealedForwardFixtures.forwardId(1L)), remainingIds(temp))
            assertEquals("whisper-server: a real cancel is not logged", emptyList<String>(), lines)
        }
    }
}
