package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class SealedOutboxTest : TempDatabaseTest() {

    private val sealed68: String = "Zm9v".repeat(17)

    private fun forward(n: Long): String = UUID(n, n).toString()

    private fun sealedCopy(n: Long, account: Long = 1L): SealedCopy = SealedCopy(forward(n), account, sealed68)

    private suspend fun insertRow(temp: TempDatabase, copy: SealedCopy, createdAtMs: Long) {
        temp.db.transaction { connection ->
            connection.prepareStatement(JobSql.INSERT_OUTBOX).use { statement ->
                statement.setString(1, copy.forwardId)
                statement.setLong(2, copy.accountId)
                statement.setString(3, copy.sealedB64)
                statement.setLong(4, createdAtMs)
                statement.executeUpdate()
            }
        }
    }

    private suspend fun forwardIds(outbox: SealedOutbox): List<String> = outbox.oldest(10).map { row -> row.copy.forwardId }

    @Test
    fun `oldest returns rows by creation time and then by forward id`() {
        val temp = openTemp()
        runBlocking {
            insertRow(temp, sealedCopy(1L), 200L)
            insertRow(temp, sealedCopy(3L), 100L)
            insertRow(temp, sealedCopy(2L), 100L)

            assertEquals("whisper-server: the oldest rows first, ties by forward id", listOf(forward(2L), forward(3L), forward(1L)), forwardIds(SealedOutbox(temp.db)))
        }
    }

    @Test
    fun `oldest honours its limit and refuses a limit outside one to a thousand`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            insertRow(temp, sealedCopy(1L), 200L)
            insertRow(temp, sealedCopy(3L), 100L)
            insertRow(temp, sealedCopy(2L), 100L)

            assertEquals("whisper-server: the limit must cut the list", listOf(forward(2L), forward(3L)), outbox.oldest(2).map { row -> row.copy.forwardId })
            for (bad in listOf(0, 1001)) {
                val failure = TestDatabases.expectFailure<IllegalArgumentException>("a read limit of $bad") { outbox.oldest(bad) }
                assertEquals("whisper-server: the refusal of a read limit of $bad", "whisper-server: the outbox read limit must be 1..1000, was $bad", failure.message)
            }
        }
    }

    @Test
    fun `delete removes one row once and answers false after`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            insertRow(temp, sealedCopy(1L), 100L)
            insertRow(temp, sealedCopy(2L), 200L)

            assertTrue("whisper-server: the first delete must remove the row", outbox.delete(forward(1L)))
            assertFalse("whisper-server: a second delete must find no row", outbox.delete(forward(1L)))
            assertEquals("whisper-server: only the other row remains", listOf(forward(2L)), forwardIds(outbox))
        }
    }

    @Test
    fun `recordAttempt counts up and answers null for an unknown row`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            insertRow(temp, sealedCopy(1L), 100L)

            assertEquals("whisper-server: the first attempt count", 1, outbox.recordAttempt(forward(1L)))
            assertEquals("whisper-server: the second attempt count", 2, outbox.recordAttempt(forward(1L)))
            assertNull("whisper-server: an unknown row has no attempt count", outbox.recordAttempt(forward(9L)))
            assertEquals("whisper-server: oldest shows the stored count", 2, outbox.oldest(10).single().attempts)
        }
    }

    @Test
    fun `deleteOlderThan removes a row created exactly at the cutoff and keeps one a millisecond later`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            insertRow(temp, sealedCopy(1L), 1_000L)
            insertRow(temp, sealedCopy(2L), 1_001L)
            insertRow(temp, sealedCopy(3L), 10L)

            assertEquals("whisper-server: the number removed", 2, outbox.deleteOlderThan(1_000L))
            assertEquals("whisper-server: only the newer row remains", listOf(forward(2L)), forwardIds(outbox))
        }
    }

    @Test
    fun `count tracks inserts and deletes`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            assertEquals("whisper-server: an empty outbox", 0, outbox.count())
            insertRow(temp, sealedCopy(1L), 100L)
            insertRow(temp, sealedCopy(2L), 100L)
            insertRow(temp, sealedCopy(3L), 100L)
            assertEquals("whisper-server: three rows counted", 3, outbox.count())
            outbox.delete(forward(2L))
            assertEquals("whisper-server: two rows after a delete", 2, outbox.count())
        }
    }

    @Test
    fun `a row read back carries the fields that were written`() {
        val temp = openTemp()
        val written = sealedCopy(4L, account = 42L)
        runBlocking {
            insertRow(temp, written, 1_234L)

            val row = SealedOutbox(temp.db).oldest(1).single()
            assertEquals("whisper-server: the forward id read back", written.forwardId, row.copy.forwardId)
            assertEquals("whisper-server: the account id read back", 42L, row.copy.accountId)
            assertEquals("whisper-server: the sealed text read back", written.sealedB64, row.copy.sealedB64)
            assertEquals("whisper-server: the creation time read back", 1_234L, row.createdAtMs)
            assertEquals("whisper-server: a new row has no attempts", 0, row.attempts)
        }
    }
}
