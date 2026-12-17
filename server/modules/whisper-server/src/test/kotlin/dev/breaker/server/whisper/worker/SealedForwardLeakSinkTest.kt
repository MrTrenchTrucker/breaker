package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// The loop's log sink is the only route by which the loop itself could write a sealed copy to a log line.
// The sealed text here carries a marker and the hand-off sees that copy, so a loop that wrote the copy to
// its sink would show the marker in a line the sink recorded. Each test first proves the marker reached
// the hand-off, so an empty or unrelated sink cannot pass by accident.
internal class SealedForwardLeakSinkTest : TempDatabaseTest() {

    private val marker = "TUFSS0VS"
    private val sealedText = marker.repeat(9)
    private val createdAt = 1_700_000_000_000L
    private val retentionMs = 86_400_000L
    private val retryMs = 30_000L

    /** What one pass left behind: its result, the lines the sink recorded, the copies the hand-off saw, and the rows still held. */
    private class PassRecord(
        val result: PassResult,
        val lines: List<String>,
        val handedOff: List<SealedCopy>,
        val rowsAfter: Int,
    )

    /** Holds one row with the marker as its sealed text, runs one pass against an intake that gives [answer], and records everything. */
    private fun passWithMarkedRow(answer: HandOffAnswer): PassRecord {
        val temp = openTemp()
        val lines = ArrayList<String>()
        val handOff = ScriptedHandOff(listOf(answer))
        return runBlocking {
            SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, sealedText = sealedText), createdAt)
            val loop = SealedForwardLoop(
                SealedOutbox(temp.db),
                handOff,
                { createdAt + 1_000L },
                retentionMs,
                retryMs,
                SealedGatedPause(0),
                { lines.add(it) },
            )
            val result = loop.passOnce()
            PassRecord(result, lines, handOff.sent, SealedOutbox(temp.db).count())
        }
    }

    @Test
    fun `a delivered copy whose sealed text the hand-off sees reaches the log sink only as the count line`() {
        val record = passWithMarkedRow(HandOffAnswer.DELIVERED)

        assertEquals("whisper-server: the hand-off must receive the one marked copy", 1, record.handedOff.size)
        assertTrue(
            "whisper-server: the marked copy must reach the hand-off, or this test proves nothing",
            record.handedOff[0].sealedB64.contains(marker),
        )
        for (line in record.lines) {
            assertFalse("whisper-server: a log line must not hold the sealed text: $line", line.contains(marker))
        }
        assertEquals(
            "whisper-server: the sink must see the count line only",
            listOf("sealed forward: sent 1, kept 0, dropped 0"),
            record.lines,
        )
        assertEquals("whisper-server: the delivered row must be gone", 0, record.rowsAfter)
        assertEquals("whisper-server: one copy sent", 1, record.result.sent)
        assertEquals("whisper-server: nothing kept", 0, record.result.kept)
        assertEquals("whisper-server: nothing dropped", 0, record.result.dropped)
        assertEquals("whisper-server: the pass ends clean", PassEnd.CLEAN, record.result.ended)
        assertFalse("whisper-server: one row is never a full batch", record.result.full)
    }

    @Test
    fun `a kept copy whose sealed text the hand-off sees reaches the log sink only as the count line`() {
        val record = passWithMarkedRow(HandOffAnswer.UNAVAILABLE)

        assertEquals("whisper-server: the hand-off must receive the one marked copy", 1, record.handedOff.size)
        assertTrue(
            "whisper-server: the marked copy must reach the hand-off, or this test proves nothing",
            record.handedOff[0].sealedB64.contains(marker),
        )
        for (line in record.lines) {
            assertFalse("whisper-server: a log line must not hold the sealed text: $line", line.contains(marker))
        }
        assertEquals(
            "whisper-server: the sink must see the count line only",
            listOf("sealed forward: sent 0, kept 1, dropped 0"),
            record.lines,
        )
        assertEquals("whisper-server: the kept row must still be held", 1, record.rowsAfter)
        assertEquals("whisper-server: the pass ends on an unavailable intake", PassEnd.UNAVAILABLE, record.result.ended)
    }
}
