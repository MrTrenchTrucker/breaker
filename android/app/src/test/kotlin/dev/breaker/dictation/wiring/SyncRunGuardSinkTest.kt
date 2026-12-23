package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.model.UserRole
import dev.breaker.dictation.core.port.PullSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pulled page is merged row by row, and a sign-in of another person can clear the history between two rows. The
 * guarded sink writes only while the run has its session. The throw is what stops the merge: the sync module's own
 * tests show that a sink that throws leaves the pull cursor as it is.
 */
class SyncRunGuardSinkTest {

    private val first = session("tok-first", 1L)
    private var stored: AddressedSession? = first
    private var marker = false
    private val run = SyncRunSession({ stored }, { marker })
    private val history = Rows()
    private val sink: PullSink = run.guardSink(history)

    /** Notes what is written and answers [answer]. */
    private class Rows : PullSink {
        val written = mutableListOf<String>()
        var answer = true

        override fun applyRemoteDelete(id: String, deletedAt: Long): Boolean {
            written += "delete $id at $deletedAt"
            return answer
        }

        override fun applyRemoteRow(row: Transcription): Boolean {
            written += "row ${row.id}"
            return answer
        }
    }

    private fun session(token: String, accountId: Long): AddressedSession = AddressedSession(
        "https://server.test",
        AuthSession("u$accountId", "user", token, UserRole.USER, setOf(TokenScope.TRANSCRIBE), accountId),
    )

    private fun row(id: String): Transcription = Transcription(id, "words", TranscriptionSource.LOCAL, "small.en", 1_200, 5L)

    private fun assertStopped(write: () -> Unit) {
        assertThrows("app: the merge must stop, not count a refused row", IllegalStateException::class.java) { write() }
    }

    @Test
    fun `rows and deletes of the open run reach the history with its own answer`() {
        run.begin()
        assertTrue(sink.applyRemoteRow(row("a")))
        assertTrue(sink.applyRemoteDelete("b", 9L))
        history.answer = false
        assertFalse(sink.applyRemoteRow(row("c")))
        assertFalse(sink.applyRemoteDelete("d", 10L))
        assertEquals(listOf("row a", "delete b at 9", "row c", "delete d at 10"), history.written)
    }

    @Test
    fun `a sign-in that starts between two rows stops the merge before the next row`() {
        run.begin()
        sink.applyRemoteRow(row("a"))
        marker = true
        assertStopped { sink.applyRemoteRow(row("b")) }
        assertEquals("app: a row of the first person lands in the cleared history", listOf("row a"), history.written)
    }

    @Test
    fun `a delete of the first person is not applied for the second`() {
        run.begin()
        stored = session("tok-second", 2L)
        assertStopped { sink.applyRemoteDelete("a", 9L) }
        assertEquals("app: a delete of the first person reaches the second", emptyList<String>(), history.written)
    }

    @Test
    fun `the merge stays stopped when the first person comes back in the same run`() {
        run.begin()
        stored = null
        assertStopped { sink.applyRemoteRow(row("a")) }
        stored = first
        assertStopped { sink.applyRemoteRow(row("b")) }
        run.end()

        run.begin()
        assertTrue("app: the next run merges the page again", sink.applyRemoteRow(row("a")))
        assertEquals(listOf("row a"), history.written)
    }

    @Test
    fun `nothing is written with no run open`() {
        assertStopped { sink.applyRemoteRow(row("a")) }
        assertStopped { sink.applyRemoteDelete("b", 9L) }
        assertEquals(emptyList<String>(), history.written)
    }
}
