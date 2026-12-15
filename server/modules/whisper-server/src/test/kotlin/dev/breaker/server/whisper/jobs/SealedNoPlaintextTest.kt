package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

internal class SealedNoPlaintextTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)
    private val sealed68: String = "Zm9v".repeat(17)
    private val sealedOther: String = "YmFy".repeat(17)

    private fun forward(n: Long): String = UUID(n, n).toString()

    private fun copy(n: Long, sealed: String = sealed68): SealedCopy = SealedCopy(forward(n), 7L, sealed)

    // Only the five methods of the seam are written; the defaults of the others come from the interface.
    private class RecordingStore : JobStoreOps {
        val calls = ArrayList<Pair<Long, String>>()

        override suspend fun claimNext(): ClaimedJob? = null

        override suspend fun beginRetryAttempt(jobId: Long): Int = throw IllegalStateException("not called")

        override suspend fun complete(jobId: Long, result: String) {
            calls.add(Pair(jobId, result))
        }

        override suspend fun fail(jobId: Long, error: String) {
            throw IllegalStateException("not called")
        }

        override suspend fun recoverInterrupted(): Int = 0
    }

    @Test
    fun `no column of any outbox row holds the result text`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = JobFixtures.claimed(store).job.id

            store.completeWithSealed(id, JobFixtures.MARKER_RESULT, copy(1L))

            val rows: List<String> = temp.db.transaction { connection ->
                TestDatabases.strings(
                    connection,
                    "SELECT forward_id || '|' || account_id || '|' || sealed_b64 || '|' || created_at_ms || '|' || attempts FROM sealed_outbox",
                )
            }
            assertEquals("whisper-server: one outbox row", 1, rows.size)
            assertFalse("whisper-server: no column of the outbox may hold the result text", rows.single().contains(JobFixtures.MARKER_RESULT))
            assertEquals(
                "whisper-server: the sealed column is the copy text exactly",
                listOf(sealed68),
                temp.db.transaction { connection -> TestDatabases.strings(connection, "SELECT sealed_b64 FROM sealed_outbox") },
            )
        }
    }

    @Test
    fun `toString of the copy and of the outbox row holds neither the result text nor the sealed text`() {
        val written = copy(2L)
        val row = SealedOutboxRow(written, JobFixtures.START.toEpochMilli(), 0)
        for (text in listOf(written.toString(), row.toString())) {
            assertFalse("whisper-server: toString must not carry the result text", text.contains(JobFixtures.MARKER_RESULT))
            assertFalse("whisper-server: toString must not carry the sealed text", text.contains(sealed68))
        }
    }

    @Test
    fun `the error for a repeated forward id names neither the result text nor the sealed text`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val first = JobFixtures.claimed(store).job.id
            store.completeWithSealed(first, "first result", copy(1L))
            val second = JobFixtures.claimed(store).job.id

            val failure = TestDatabases.expectFailure<Exception>("a repeated forward id") {
                store.completeWithSealed(second, JobFixtures.MARKER_RESULT, copy(1L, sealedOther))
            }

            val message = failure.message.orEmpty()
            assertFalse("whisper-server: the refusal must not name the result text", message.contains(JobFixtures.MARKER_RESULT))
            assertFalse("whisper-server: the refusal must not name the sealed text", message.contains(sealedOther))
        }
    }

    @Test
    fun `the default seam keeps no seal target`() {
        val store = RecordingStore()
        runBlocking {
            assertNull("whisper-server: the default seal target is null", store.sealTarget(1L))
        }
    }

    @Test
    fun `the default completeWithSealed passes a null copy to complete with the same arguments`() {
        val store = RecordingStore()
        runBlocking {
            store.completeWithSealed(1L, "plain result", null)
        }
        assertEquals(
            "whisper-server: the default must call complete with the same arguments",
            listOf(Pair(1L, "plain result")),
            store.calls,
        )
    }

    @Test
    fun `the default completeWithSealed refuses a copy and names neither the result nor the sealed text`() {
        val store = RecordingStore()
        runBlocking {
            val failure = TestDatabases.expectFailure<UnsupportedOperationException>("a copy on the default store") {
                store.completeWithSealed(2L, JobFixtures.MARKER_RESULT, copy(1L))
            }

            val message = failure.message.orEmpty()
            assertFalse("whisper-server: the refusal must not name the result text", message.contains(JobFixtures.MARKER_RESULT))
            assertFalse("whisper-server: the refusal must not name the sealed text", message.contains(sealed68))
        }
        assertEquals("whisper-server: the refused copy must not reach complete", 0, store.calls.size)
    }
}
