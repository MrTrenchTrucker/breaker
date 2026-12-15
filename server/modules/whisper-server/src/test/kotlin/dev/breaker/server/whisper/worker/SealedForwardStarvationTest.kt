package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.SealedOutbox
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One full account must not starve the others: after an account answered full the pass reads on,
 * leaving the full accounts out, up to a bounded number of reads. A full account's rows stay held
 * and its answered row counts one attempt; rows skipped inside a full account are never handed
 * over and hold none. The scripts are short on purpose: ScriptedHandOff answers by call index
 * and the loop hands over one row per full account, then skips the account's remaining rows.
 */
internal class SealedForwardStarvationTest : TempDatabaseTest() {

    private val createdAt = 1_700_000_000_000L
    private val retentionMs = 86_400_000L
    private val retryMs = 30_000L
    private val time = MutableNow(createdAt + 1_000L)

    private fun loopOver(temp: TempDatabase, handOff: SealedHandOff, lines: MutableList<String>): SealedForwardLoop =
        SealedForwardLoop(SealedOutbox(temp.db), handOff, { time.now() }, retentionMs, retryMs, SealedGatedPause(0), { lines.add(it) })

    private suspend fun insert(temp: TempDatabase, n: Long, account: Long, at: Long) =
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(n, account = account), at)

    private suspend fun remainingIds(temp: TempDatabase): List<String> =
        SealedOutbox(temp.db).oldest(100).map { row -> row.copy.forwardId }

    private suspend fun attemptsOf(temp: TempDatabase, forwardId: String): Int =
        SealedOutbox(temp.db).oldest(100).first { row -> row.copy.forwardId == forwardId }.attempts

    private fun sentIds(handOff: ScriptedHandOff): List<String> = handOff.sent.map { copy -> copy.forwardId }

    @Test
    fun `one full account holding the whole batch does not starve another account's newer row`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.ACCOUNT_FULL, HandOffAnswer.DELIVERED))
        runBlocking {
            for (n in 1L..10L) insert(temp, n, 1L, createdAt + (n - 1L))
            insert(temp, 11L, 2L, createdAt + 100L)

            loopOver(temp, handOff, lines).passOnce()

            assertTrue(
                "whisper-server: the other account's newer row is delivered",
                sentIds(handOff).contains(SealedForwardFixtures.forwardId(11L)),
            )
            assertEquals(
                "whisper-server: the other account's row is gone and the full account's ten rows stay",
                List(10) { n -> SealedForwardFixtures.forwardId(n + 1L) },
                remainingIds(temp),
            )
            assertEquals(
                "whisper-server: the answered row holds one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(1L)),
            )
            for (n in 2L..10L) {
                assertEquals(
                    "whisper-server: the skipped rows hold no attempt",
                    0,
                    attemptsOf(temp, SealedForwardFixtures.forwardId(n)),
                )
            }
            assertEquals(
                "whisper-server: the pass logs its counts once",
                listOf("sealed forward: sent 1, kept 1, dropped 0"),
                lines,
            )
        }
    }

    @Test
    fun `two full accounts at once are passed over and the third account is reached`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(
            listOf(HandOffAnswer.ACCOUNT_FULL, HandOffAnswer.ACCOUNT_FULL, HandOffAnswer.DELIVERED),
        )
        runBlocking {
            for (n in 1L..10L) insert(temp, n, 1L, createdAt + (n - 1L))
            for (n in 11L..20L) insert(temp, n, 2L, createdAt + 10L + (n - 11L))
            insert(temp, 21L, 3L, createdAt + 100L)

            loopOver(temp, handOff, lines).passOnce()

            assertTrue(
                "whisper-server: the third account's newer row is delivered",
                sentIds(handOff).contains(SealedForwardFixtures.forwardId(21L)),
            )
            assertEquals(
                "whisper-server: the third account's row is gone and the two full accounts' twenty rows stay",
                List(20) { n -> SealedForwardFixtures.forwardId(n + 1L) },
                remainingIds(temp),
            )
            assertEquals(
                "whisper-server: the first answered row holds one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(1L)),
            )
            assertEquals(
                "whisper-server: the second answered row holds one attempt",
                1,
                attemptsOf(temp, SealedForwardFixtures.forwardId(11L)),
            )
            for (n in 2L..10L) {
                assertEquals(
                    "whisper-server: the first full account's skipped rows hold no attempt",
                    0,
                    attemptsOf(temp, SealedForwardFixtures.forwardId(n)),
                )
            }
            for (n in 12L..20L) {
                assertEquals(
                    "whisper-server: the second full account's skipped rows hold no attempt",
                    0,
                    attemptsOf(temp, SealedForwardFixtures.forwardId(n)),
                )
            }
        }
    }

    @Test
    fun `the full account's rows are kept, never deleted, and keep counting attempts across passes`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.ACCOUNT_FULL, HandOffAnswer.DELIVERED, HandOffAnswer.ACCOUNT_FULL))
        runBlocking {
            insert(temp, 1L, 1L, createdAt)
            insert(temp, 2L, 2L, createdAt + 1L)

            val loop = loopOver(temp, handOff, lines)
            loop.passOnce()
            loop.passOnce()

            assertEquals(
                "whisper-server: the full account's row is still held after two passes",
                listOf(SealedForwardFixtures.forwardId(1L)),
                remainingIds(temp),
            )
            assertEquals("whisper-server: its attempts counted twice", 2, attemptsOf(temp, SealedForwardFixtures.forwardId(1L)))
            assertEquals(
                "whisper-server: the full account's row was handed over twice and the other once",
                listOf(SealedForwardFixtures.forwardId(1L), SealedForwardFixtures.forwardId(2L), SealedForwardFixtures.forwardId(1L)),
                sentIds(handOff),
            )
        }
    }

    @Test
    fun `the pass is bounded at four reads of a batch even when every account is full`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(emptyList(), HandOffAnswer.ACCOUNT_FULL)
        runBlocking {
            for (account in 1L..6L) {
                for (step in 0L..9L) {
                    val n = (account - 1L) * 10L + step + 1L
                    insert(temp, n, account, createdAt + n)
                }
            }

            loopOver(temp, handOff, lines).passOnce()

            assertEquals("whisper-server: the pass makes exactly four hand-off calls", 4, handOff.sent.size)
            assertEquals(
                "whisper-server: the four calls belong to accounts one to four in that order",
                listOf(1L, 2L, 3L, 4L),
                handOff.sent.map { copy -> copy.accountId },
            )
            for (account in 5L..6L) {
                val rows = SealedOutbox(temp.db).oldest(100).filter { row -> row.copy.accountId == account }
                assertEquals("whisper-server: account $account kept all ten rows", 10, rows.size)
                assertEquals("whisper-server: account $account saw no attempt", 0, rows.sumOf { row -> row.attempts })
            }
            assertEquals(
                "whisper-server: the pass logs its counts once",
                listOf("sealed forward: sent 0, kept 4, dropped 0"),
                lines,
            )
        }
    }

    @Test
    fun `account ids of one digit and eighteen digits are both excluded correctly`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(HandOffAnswer.ACCOUNT_FULL, HandOffAnswer.DELIVERED))
        runBlocking {
            for (n in 1L..10L) insert(temp, n, 1L, createdAt + (n - 1L))
            insert(temp, 11L, 999_999_999_999_999_999L, createdAt + 100L)

            loopOver(temp, handOff, lines).passOnce()

            assertTrue(
                "whisper-server: the eighteen-digit account's row is delivered",
                sentIds(handOff).contains(SealedForwardFixtures.forwardId(11L)),
            )
            assertEquals(
                "whisper-server: its row is gone and the one-digit account's ten rows stay",
                List(10) { n -> SealedForwardFixtures.forwardId(n + 1L) },
                remainingIds(temp),
            )
        }
    }
}