package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

internal class SealedOutboxExclusionTest : TempDatabaseTest() {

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

    @Test
    fun `oldestExcluding returns the oldest rows first leaving out the given accounts`() {
        val temp = openTemp()
        runBlocking {
            insertRow(temp, sealedCopy(1L, account = 1L), 50L)
            insertRow(temp, sealedCopy(2L, account = 2L), 100L)
            insertRow(temp, sealedCopy(3L, account = 2L), 100L)
            insertRow(temp, sealedCopy(4L, account = 3L), 300L)

            assertEquals(
                "whisper-server: the oldest rows first, ties by forward id, the excluded account left out",
                listOf(forward(2L), forward(3L), forward(4L)),
                SealedOutbox(temp.db).oldestExcluding(10, listOf(1L)).map { row -> row.copy.forwardId },
            )
        }
    }

    @Test
    fun `oldestExcluding honours its limit and refuses a limit outside one to a thousand`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            insertRow(temp, sealedCopy(1L), 100L)
            insertRow(temp, sealedCopy(2L), 200L)
            insertRow(temp, sealedCopy(3L), 300L)

            assertEquals(
                "whisper-server: the limit must cut the list",
                listOf(forward(1L), forward(2L)),
                outbox.oldestExcluding(2, listOf(9L)).map { row -> row.copy.forwardId },
            )
            for (bad in listOf(0, 1001)) {
                val failure = TestDatabases.expectFailure<IllegalArgumentException>("a read limit of $bad") {
                    outbox.oldestExcluding(bad, listOf(9L))
                }
                assertEquals(
                    "whisper-server: the refusal of a read limit of $bad",
                    "whisper-server: the outbox read limit must be 1..1000, was $bad",
                    failure.message,
                )
            }
        }
    }

    @Test
    fun `oldestExcluding returns the same rows as oldest when the excluded account has none`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            insertRow(temp, sealedCopy(1L), 100L)
            insertRow(temp, sealedCopy(2L), 200L)

            assertEquals(
                "whisper-server: the same rows as the plain read, in the same order",
                outbox.oldest(10).map { row -> row.copy.forwardId },
                outbox.oldestExcluding(10, listOf(9L)).map { row -> row.copy.forwardId },
            )
        }
    }

    @Test
    fun `an empty exclusion list is refused with the stated message`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("an empty exclusion list") {
                outbox.oldestExcluding(10, emptyList())
            }
            assertEquals(
                "whisper-server: the refusal names the bound and the count",
                "whisper-server: the outbox exclusion must hold 1..64 account ids, was 0",
                failure.message,
            )
        }
    }

    @Test
    fun `a list over the bound is refused with the stated message`() {
        val temp = openTemp()
        val outbox = SealedOutbox(temp.db)
        runBlocking {
            val tooMany = List(65) { (it + 1).toLong() }
            val failure = TestDatabases.expectFailure<IllegalArgumentException>("an exclusion list over the bound") {
                outbox.oldestExcluding(10, tooMany)
            }
            assertEquals(
                "whisper-server: the refusal names the bound and the count",
                "whisper-server: the outbox exclusion must hold 1..64 account ids, was 65",
                failure.message,
            )
        }
    }

    @Test
    fun `one excluded id leaves exactly one placeholder and excludes that account`() {
        val placeholders = JobSql.outboxOldestExcluding(1).substringBefore("ORDER BY").count { character -> character == '?' }
        assertEquals("whisper-server: one id must leave exactly one placeholder", 1, placeholders)
        val temp = openTemp()
        runBlocking {
            insertRow(temp, sealedCopy(1L, account = 1L), 100L)
            insertRow(temp, sealedCopy(2L, account = 2L), 200L)

            assertEquals(
                "whisper-server: the one excluded account is left out and the other stays",
                listOf(forward(2L)),
                SealedOutbox(temp.db).oldestExcluding(10, listOf(1L)).map { row -> row.copy.forwardId },
            )
        }
    }

    @Test
    fun `three excluded ids leave exactly three placeholders and exclude those accounts`() {
        val placeholders = JobSql.outboxOldestExcluding(3).substringBefore("ORDER BY").count { character -> character == '?' }
        assertEquals("whisper-server: three ids must leave exactly three placeholders", 3, placeholders)
        val temp = openTemp()
        runBlocking {
            insertRow(temp, sealedCopy(1L, account = 1L), 100L)
            insertRow(temp, sealedCopy(2L, account = 2L), 200L)
            insertRow(temp, sealedCopy(3L, account = 3L), 300L)
            insertRow(temp, sealedCopy(4L, account = 4L), 400L)

            assertEquals(
                "whisper-server: the three excluded accounts are left out and the fourth stays",
                listOf(forward(4L)),
                SealedOutbox(temp.db).oldestExcluding(10, listOf(1L, 2L, 3L)).map { row -> row.copy.forwardId },
            )
        }
    }
}