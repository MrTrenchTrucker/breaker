package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The outbox row cap: at [SealedOutbox.MAX_OUTBOX_ROWS] held rows a completed job still finishes,
 * but no sealed copy is written and the refusal is counted for the worker to drain. The rows are
 * seeded by direct SQL the way [SealedForwardFixtures.insertRow] does, in one batched transaction.
 */
internal class OutboxRowCapTest : TempDatabaseTest() {
    private val clock = MutableClock(JobFixtures.START)
    private val sealed68: String = "Zm9v".repeat(17)

    private fun forward(n: Long): String = UUID(n, n).toString()

    private fun copy(n: Long): SealedCopy = SealedCopy(forward(n), 7L, sealed68)

    /** Seeds [count] outbox rows by direct SQL, in one transaction, like the fixtures do. */
    private suspend fun seedRows(temp: TempDatabase, count: Int) {
        temp.db.transaction { connection ->
            connection.prepareStatement(JobSql.INSERT_OUTBOX).use { statement ->
                for (index in 1..count) {
                    statement.setString(1, forward(index.toLong()))
                    statement.setLong(2, 1L)
                    statement.setString(3, sealed68)
                    statement.setLong(4, JobFixtures.START.toEpochMilli() + index)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        }
    }

    private suspend fun outboxCount(temp: TempDatabase): Int = SealedOutbox(temp.db).count()

    @Test
    fun `a copy at the row cap is refused, the job still finishes and the refusal is counted`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            seedRows(temp, SealedOutbox.MAX_OUTBOX_ROWS)
            val id = JobFixtures.claimed(store).job.id
            store.completeWithSealed(id, "the result text", copy(1L))

            assertEquals("whisper-server: the job must be done at the cap", JobStatus.DONE, store.get(id)!!.status)
            assertEquals(
                "whisper-server: the outbox must still hold exactly the cap",
                SealedOutbox.MAX_OUTBOX_ROWS,
                outboxCount(temp),
            )
            assertEquals("whisper-server: the refusal must be counted", 1L, store.takeSealedCapRefusals())
            assertEquals("whisper-server: draining resets the count", 0L, store.takeSealedCapRefusals())
        }
    }

    @Test
    fun `a copy one row below the cap is accepted`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            seedRows(temp, SealedOutbox.MAX_OUTBOX_ROWS - 1)
            val id = JobFixtures.claimed(store).job.id
            store.completeWithSealed(id, "the result text", copy(SealedOutbox.MAX_OUTBOX_ROWS.toLong() + 1L))

            assertEquals("whisper-server: the job must be done below the cap", JobStatus.DONE, store.get(id)!!.status)
            assertEquals(
                "whisper-server: the copy must land one row below the cap",
                SealedOutbox.MAX_OUTBOX_ROWS,
                outboxCount(temp),
            )
            assertEquals("whisper-server: nothing is refused below the cap", 0L, store.takeSealedCapRefusals())
        }
    }

    @Test
    fun `a second completion at the cap is refused too and its job still finishes`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            seedRows(temp, SealedOutbox.MAX_OUTBOX_ROWS)
            val first = JobFixtures.claimed(store).job.id
            store.completeWithSealed(first, "first result", copy(1L))
            assertEquals("whisper-server: the first refusal is counted", 1L, store.takeSealedCapRefusals())

            val second = JobFixtures.claimed(store).job.id
            store.completeWithSealed(second, "second result", copy(2L))

            assertEquals("whisper-server: the second job must also be done", JobStatus.DONE, store.get(second)!!.status)
            assertEquals(
                "whisper-server: the outbox must still hold exactly the cap",
                SealedOutbox.MAX_OUTBOX_ROWS,
                outboxCount(temp),
            )
            assertEquals("whisper-server: the second refusal is counted", 1L, store.takeSealedCapRefusals())
        }
    }
}
