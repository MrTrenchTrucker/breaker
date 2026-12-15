package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.SealedOutbox
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sealed text, the forward id and the service key must never reach a log line or a toString. The
 * sealed text is a marker: the base64 of "MARKER" repeated, which is valid sealed base64 of 72 characters.
 * The key is built here, not a literal of key length.
 */
internal class SealedForwardNoLeakTest : TempDatabaseTest() {

    private val marker = "TUFSS0VS"
    private val sealedText = marker.repeat(9)
    private val key = "svc-key-svc-key-"
    private val forwardId = SealedForwardFixtures.forwardId(1L)
    private val createdAt = 1_700_000_000_000L
    private val retentionMs = 86_400_000L
    private val retryMs = 30_000L
    private val time = MutableNow(createdAt + 1_000L)

    private fun loopOver(temp: TempDatabase, handOff: SealedHandOff, lines: MutableList<String>): SealedForwardLoop =
        SealedForwardLoop(SealedOutbox(temp.db), handOff, { time.now() }, retentionMs, retryMs, SealedGatedPause(0), { lines.add(it) })

    /** Fails the test if a line holds the sealed text, the forward id or the key; the line itself is never printed. */
    private fun assertNoSecretInLines(lines: List<String>) {
        for (line in lines) {
            assertFalse(
                "whisper-server: a log line must not hold the sealed text, the forward id or the service key",
                line.contains(marker) || line.contains(forwardId) || line.contains(key),
            )
        }
    }

    @Test
    fun `no answer of the intake writes the sealed text, the forward id or the key to a log line`() {
        for (answer in HandOffAnswer.values()) {
            val temp = openTemp()
            val lines = ArrayList<String>()
            runBlocking {
                SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, sealedText = sealedText), createdAt)

                loopOver(temp, ScriptedHandOff(listOf(answer)), lines).passOnce()

                assertNoSecretInLines(lines)
            }
        }
    }

    @Test
    fun `an exception whose message holds the sealed text leaves no trace in the log`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, sealedText = sealedText), createdAt)
            val failing = ThrowingHandOff(IllegalStateException("whisper-server test: refused $sealedText for $forwardId with $key"))

            val result = loopOver(temp, failing, lines).passOnce()

            assertEquals("whisper-server: the failing hand-off is an unavailable intake", PassEnd.UNAVAILABLE, result.ended)
            assertNoSecretInLines(lines)
            assertEquals("whisper-server: the pass logs its counts only", listOf("sealed forward: sent 0, kept 1, dropped 0"), lines)
        }
    }

    @Test
    fun `the toString of the loop, of a pass result and of the adapter hold neither the sealed text nor the key`() {
        val temp = openTemp()
        val loop = SealedForwardLoop(
            SealedOutbox(temp.db),
            ScriptedHandOff(emptyList()),
            { time.now() },
            retentionMs,
            retryMs,
            SealedGatedPause(0),
            { _ -> },
        )
        val result = PassResult(1, 0, 0, PassEnd.CLEAN, false)
        val adapter = HttpSealedHandOff("http://127.0.0.1:9", key)

        for (text in listOf(loop.toString(), result.toString(), adapter.toString())) {
            assertFalse(
                "whisper-server: a toString must not hold the sealed text or the service key",
                text.contains(marker) || text.contains(key),
            )
        }
    }

    @Test
    fun `after a delivered pass the outbox is empty and every log line is fixed words and counts`() {
        val temp = openTemp()
        val lines = ArrayList<String>()
        runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, sealedText = sealedText), createdAt)

            loopOver(temp, ScriptedHandOff(listOf(HandOffAnswer.DELIVERED)), lines).passOnce()

            assertEquals(
                "whisper-server: the delivered row is gone",
                emptyList<String>(),
                SealedOutbox(temp.db).oldest(10).map { row -> row.copy.forwardId },
            )
            assertEquals("whisper-server: one line of counts", listOf("sealed forward: sent 1, kept 0, dropped 0"), lines)
            for (line in lines) {
                assertTrue(
                    "whisper-server: every log line starts with the fixed words",
                    line.startsWith("sealed forward"),
                )
                assertTrue(
                    "whisper-server: every log line holds only letters, digits, spaces and the punctuation of the counts",
                    line.all { character -> character.isLetterOrDigit() || character in " ,:;()" },
                )
            }
        }
    }
}
