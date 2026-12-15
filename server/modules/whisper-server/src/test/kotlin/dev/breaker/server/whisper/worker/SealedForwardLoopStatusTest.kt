package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.jobs.SealedOutbox
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One pass per intake answer: what happens to the row (deleted, kept with one attempt, or dropped) and
 * the counts the pass logs. Every row is created at the start of the test's clock, well inside the
 * retention, so no row is dropped as old here.
 */
internal class SealedForwardLoopStatusTest : TempDatabaseTest() {

    private val createdAt = 1_700_000_000_000L
    private val retentionMs = 86_400_000L
    private val retryMs = 30_000L
    private val time = MutableNow(createdAt + 1_000L)

    private fun loopOver(temp: TempDatabase, handOff: SealedHandOff, lines: MutableList<String>): SealedForwardLoop =
        SealedForwardLoop(SealedOutbox(temp.db), handOff, { time.now() }, retentionMs, retryMs, log = { lines.add(it) })

    private suspend fun remainingIds(temp: TempDatabase): List<String> =
        SealedOutbox(temp.db).oldest(100).map { row -> row.copy.forwardId }

    private suspend fun attemptsOf(temp: TempDatabase, forwardId: String): Int? =
        SealedOutbox(temp.db).oldest(100).firstOrNull { row -> row.copy.forwardId == forwardId }?.attempts

    @Test
    fun `a delivered copy leaves the outbox and the pass logs one line of counts`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)

            val result = loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.DELIVERED)), lines).passOnce()

            assertEquals("whisper-server: a delivered copy counts as sent", 1, result.sent)
            assertEquals("whisper-server: a delivered copy is not kept", 0, result.kept)
            assertEquals("whisper-server: a delivered copy is not dropped", 0, result.dropped)
            assertEquals("whisper-server: the pass ends clean", PassEnd.CLEAN, result.ended)
            assertEquals("whisper-server: the delivered row is gone", emptyList<String>(), remainingIds(temp))
            assertEquals(
                "whisper-server: the pass logs its counts once",
                listOf("sealed forward: sent 1, kept 0, dropped 0"),
                lines,
            )
        }
    }

    @Test
    fun `an already held copy is deleted and counted as sent`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)

            val result = loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.ALREADY_HELD)), lines).passOnce()

            assertEquals("whisper-server: an already held copy counts as sent", 1, result.sent)
            assertEquals("whisper-server: an already held copy is not kept", 0, result.kept)
            assertEquals("whisper-server: the already held row is gone", emptyList<String>(), remainingIds(temp))
            assertEquals(
                "whisper-server: the pass logs its counts once",
                listOf("sealed forward: sent 1, kept 0, dropped 0"),
                lines,
            )
        }
    }

    @Test
    fun `a full account keeps its row with one attempt and skips that account's other row, not the other account's`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.ACCOUNT_FULL))
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, account = 1L), createdAt)
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(2L, account = 1L), createdAt)
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(3L, account = 2L), createdAt)

            val result = loopOver(temp, handOff, lines).passOnce()

            assertEquals("whisper-server: the full account's row is kept", 1, result.kept)
            assertEquals("whisper-server: the other account's row is sent", 1, result.sent)
            assertEquals("whisper-server: a full account ends the pass clean", PassEnd.CLEAN, result.ended)
            assertEquals(
                "whisper-server: the same-account row is not handed over, the other account's row is",
                listOf(SealedForwardFixtures.forwardId(1L), SealedForwardFixtures.forwardId(3L)),
                handOff.sent.map { copy -> copy.forwardId },
            )
            assertEquals(
                "whisper-server: the full account's row keeps its one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(1L)),
            )
            assertEquals(
                "whisper-server: the skipped row is still held with no attempt",
                0,
                attemptsOf(temp, SealedForwardFixtures.forwardId(2L)),
            )
            assertEquals("whisper-server: the pass logs its counts once", listOf("sealed forward: sent 1, kept 1, dropped 0"), lines)
        }
    }

    @Test
    fun `a no-such-account copy is deleted and counted as dropped`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)

            val result = loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.NO_ACCOUNT)), lines).passOnce()

            assertEquals("whisper-server: a no-such-account copy is dropped", 1, result.dropped)
            assertEquals("whisper-server: a no-such-account copy is not sent", 0, result.sent)
            assertEquals("whisper-server: the dropped row is gone", emptyList<String>(), remainingIds(temp))
            assertEquals("whisper-server: the pass logs its counts once", listOf("sealed forward: sent 0, kept 0, dropped 1"), lines)
        }
    }

    @Test
    fun `a 413 is dropped, including at the one byte edge of 786,369 against 786,368 sealed bytes`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val intakeLimit = 786_368
        val sealedText = "Zm9v".repeat(262_123)
        runBlocking {
            val decodedBytes = Base64.getDecoder().decode(sealedText).size
            assertEquals("whisper-server: the copy is one byte over the intake limit", intakeLimit + 1, decodedBytes)
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, sealedText = sealedText), createdAt)

            val result = loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.TOO_LARGE)), lines).passOnce()

            assertEquals("whisper-server: a 413 copy is dropped", 1, result.dropped)
            assertEquals("whisper-server: a 413 copy is not sent", 0, result.sent)
            assertEquals("whisper-server: the 413 row is gone", emptyList<String>(), remainingIds(temp))
            assertEquals("whisper-server: the pass logs its counts once", listOf("sealed forward: sent 0, kept 0, dropped 1"), lines)
        }
    }

    @Test
    fun `a bad request is dropped and the pass also logs the refused request shape`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)

            val result = loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.BAD_REQUEST)), lines).passOnce()

            assertEquals("whisper-server: a bad request is dropped", 1, result.dropped)
            assertEquals("whisper-server: the bad request row is gone", emptyList<String>(), remainingIds(temp))
            assertEquals(
                "whisper-server: a bad request logs the counts and then the refused request shape",
                listOf(
                    "sealed forward: sent 0, kept 0, dropped 1",
                    "sealed forward: the intake refused the request shape for 1 sealed copies",
                ),
                lines,
            )
        }
    }

    @Test
    fun `a refused service key keeps the rows, ends the pass and logs only the alarm with the held count`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.BAD_KEY))
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(2L), createdAt)

            val result = loopOver(temp, handOff, lines).passOnce()

            assertEquals("whisper-server: a refused key ends the pass", PassEnd.BAD_KEY, result.ended)
            assertEquals("whisper-server: a refused key is not counted as kept", 0, result.kept)
            assertEquals("whisper-server: the row after the refused one is not handed over", listOf(SealedForwardFixtures.forwardId(1L)), handOff.sent.map { copy -> copy.forwardId })
            assertEquals(
                "whisper-server: the refused row keeps its one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(1L)),
            )
            assertEquals(
                "whisper-server: both rows are still held after a refused key",
                2,
                remainingIds(temp).size,
            )
            assertEquals(
                "whisper-server: the only line is the alarm, with the two held copies",
                listOf("sealed forward: sync-api refused the service key; 2 sealed copies held"),
                lines,
            )
        }
    }

    @Test
    fun `an unavailable intake keeps the row with one attempt and ends the pass before the second row`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.UNAVAILABLE))
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(2L), createdAt)

            val result = loopOver(temp, handOff, lines).passOnce()

            assertEquals("whisper-server: an unavailable intake ends the pass", PassEnd.UNAVAILABLE, result.ended)
            assertEquals("whisper-server: the unavailable row is kept", 1, result.kept)
            assertEquals("whisper-server: nothing is sent", 0, result.sent)
            assertEquals("whisper-server: the second row is not handed over", listOf(SealedForwardFixtures.forwardId(1L)), handOff.sent.map { copy -> copy.forwardId })
            assertEquals(
                "whisper-server: the unavailable row keeps its one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(1L)),
            )
            assertEquals("whisper-server: the pass logs its counts once", listOf("sealed forward: sent 0, kept 1, dropped 0"), lines)
        }
    }

    @Test
    fun `a hand-off that throws IllegalStateException counts as unavailable and its text reaches no log line`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L), createdAt)
            val failing = ThrowingHandOff(IllegalStateException("whisper-server test: the hand-off failed with secret-text"))

            val result = loopOver(temp, failing, lines).passOnce()

            assertEquals("whisper-server: a throwing hand-off is an unavailable intake", PassEnd.UNAVAILABLE, result.ended)
            assertEquals("whisper-server: the row that failed is kept", 1, result.kept)
            assertEquals(
                "whisper-server: the failed row keeps its one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(1L)),
            )
            assertEquals("whisper-server: the pass logs its counts only", listOf("sealed forward: sent 0, kept 1, dropped 0"), lines)
            assertTrue(
                "whisper-server: the exception text must not reach a log line: $lines",
                lines.none { line -> line.contains("secret-text") },
            )
        }
    }

    @Test
    fun `an empty outbox gives an all-zero clean pass and logs nothing`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            val result = loopOver(temp, ScriptedHandOff(emptyList()), lines).passOnce()

            assertEquals("whisper-server: an empty pass sends nothing", 0, result.sent)
            assertEquals("whisper-server: an empty pass keeps nothing", 0, result.kept)
            assertEquals("whisper-server: an empty pass drops nothing", 0, result.dropped)
            assertEquals("whisper-server: an empty pass is not full", false, result.full)
            assertEquals("whisper-server: an empty pass ends clean", PassEnd.CLEAN, result.ended)
            assertEquals("whisper-server: an empty pass logs no line", emptyList<String>(), lines)
        }
    }

    @Test
    fun `a zero retention or a zero retry interval is refused with a message that names it`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        val noRetention = TestDatabases.expectFailure<IllegalArgumentException>("a zero retention") {
            SealedForwardLoop(outbox, ScriptedHandOff(emptyList()), { time.now() }, 0L, retryMs)
        }
        assertEquals(
            "whisper-server: the refusal of a zero retention names it",
            "whisper-server: the sealed retention must be positive, was 0",
            noRetention.message,
        )
        val noRetry = TestDatabases.expectFailure<IllegalArgumentException>("a zero retry interval") {
            SealedForwardLoop(outbox, ScriptedHandOff(emptyList()), { time.now() }, retentionMs, 0L)
        }
        assertEquals(
            "whisper-server: the refusal of a zero retry interval names it",
            "whisper-server: the sealed retry interval must be positive, was 0",
            noRetry.message,
        )
    }
}
