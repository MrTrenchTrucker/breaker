package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.HeldSnapshot
import dev.breaker.server.whisper.db.SqliteDatabase
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.worker.SealedForwardFixtures
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// A number nothing else in the database has, and a second account made after it.
private const val ERASED: Long = 7340017L
private const val OTHER: Long = 42L
private const val SEALED_MARKER: String = "ZXJh"
private val KEY: String = "Q".repeat(43) + "="

internal class AccountEraseStoreTest : TempDatabaseTest() {
    private val clock = MutableClock(JobFixtures.START)

    /** For both accounts: a done, a failed, a processing and a queued job, a language, a seal target, a sealed row. */
    private suspend fun fill(temp: TempDatabase, store: JobStore) {
        val sealed = store.enqueue(OTHER, JobFixtures.audio(2))
        store.claimNext()
        store.complete(sealed, "other-result")
        JobFixtures.doneJob(store, ERASED, JobFixtures.MARKER_RESULT)
        JobFixtures.failedJob(store, ERASED)
        JobFixtures.claimedWithLanguage(store, "fi", ERASED)
        store.enqueue(ERASED, JobFixtures.MARKER_AUDIO, "sv", KEY)
        store.enqueue(OTHER, JobFixtures.audio(3), "de", KEY)
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(1L, ERASED, SEALED_MARKER.repeat(17)), 1L)
        SealedForwardFixtures.insertRow(temp.db, SealedForwardFixtures.copy(2L, OTHER), 1L)
    }

    private suspend fun counts(temp: TempDatabase, account: Long): List<Long> = temp.db.transaction { connection ->
        listOf(
            "SELECT count(*) FROM jobs WHERE owner_account_id = $account",
            "SELECT count(*) FROM job_languages WHERE job_id IN (SELECT id FROM jobs WHERE owner_account_id = $account)",
            "SELECT count(*) FROM job_seal_targets WHERE job_id IN (SELECT id FROM jobs WHERE owner_account_id = $account)",
            "SELECT count(*) FROM sealed_outbox WHERE account_id = $account",
        ).map { sql -> TestDatabases.longs(connection, sql).single() }
    }

    private suspend fun total(temp: TempDatabase, table: String): Long =
        temp.db.transaction { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM $table").single() }

    @Test
    fun `every row of the account is gone from each table and the other account keeps every row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            fill(temp, store)
            assertEquals("jobs, languages, seal targets, sealed rows before", listOf(4L, 2L, 1L, 1L), counts(temp, ERASED))
            val others = counts(temp, OTHER)
            assertEquals("the second account holds rows", listOf(2L, 1L, 1L, 1L), others)

            store.eraseAccount(ERASED, false)

            assertEquals("jobs, languages, seal targets, sealed rows after", listOf(0L, 0L, 0L, 0L), counts(temp, ERASED))
            assertEquals("the second account keeps every row", others, counts(temp, OTHER))
            assertEquals("jobs left", 2L, total(temp, "jobs"))
            assertEquals("job_languages left", 1L, total(temp, "job_languages"))
            assertEquals("job_seal_targets left", 1L, total(temp, "job_seal_targets"))
            assertEquals("sealed_outbox left", 1L, total(temp, "sealed_outbox"))
            store.eraseAccount(ERASED, false)
            store.eraseAccount(999L, true)
            assertEquals("a repeated call removes nothing more", others, counts(temp, OTHER))
        }
    }

    /** Where the account id stands, looked for in every column of every table the database itself names. */
    private fun hits(connection: Connection): List<String> {
        val found = ArrayList<String>()
        for (table in TestDatabases.tableNames(connection)) {
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT * FROM \"$table\"").use { rows ->
                    while (rows.next()) {
                        for (column in 1..rows.metaData.columnCount) {
                            val hit = when (val value: Any? = rows.getObject(column)) {
                                null -> false
                                is ByteArray -> TestDatabases.containsBytes(value, ERASED.toString().toByteArray())
                                is Number -> value.toLong() == ERASED
                                else -> value.toString().contains(ERASED.toString())
                            }
                            if (hit) found.add("$table.${rows.metaData.getColumnName(column)}")
                        }
                    }
                }
            }
        }
        return found.distinct().sorted()
    }

    @Test
    fun `nothing of the account is left in any table the database names`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            fill(temp, store)
            val before = temp.db.transaction { hits(it) }
            assertTrue(
                "the scan must see the account before the erase, got $before",
                before.containsAll(listOf("jobs.owner_account_id", "sealed_outbox.account_id")),
            )

            store.eraseAccount(ERASED, true)

            assertEquals("the account id is still stored", emptyList<String>(), temp.db.transaction { hits(it) })
        }
    }

    @Test
    fun `no byte of the audio, the result or the sealed copy is left in the database files`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val needles = listOf(
            JobFixtures.MARKER_PROBE,
            JobFixtures.MARKER_RESULT.toByteArray(),
            SEALED_MARKER.repeat(17).toByteArray(),
        )
        runBlocking {
            fill(temp, store)
            for (needle in needles) {
                assertFalse("the bytes must be there before", TestDatabases.filesHolding(temp, needle).isEmpty())
            }

            store.eraseAccount(ERASED, false)

            for (needle in needles) {
                assertEquals("erased bytes are left", emptyList<String>(), TestDatabases.filesHolding(temp, needle))
            }
        }
    }

    @Test
    fun `a busy log is no error, and the next call empties it though no row is left`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            store.enqueue(ERASED, JobFixtures.MARKER_AUDIO)
            assertFalse("the audio must be there before", TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE).isEmpty())
            val reader = HeldSnapshot.open(temp.file)
            try {
                store.eraseAccount(ERASED, false)
            } finally {
                HeldSnapshot.release(reader)
            }

            assertEquals("the rows are gone already", 0L, total(temp, "jobs"))
            assertFalse("the bytes are still in a file", TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE).isEmpty())

            store.eraseAccount(ERASED, false)
            assertEquals("bytes left", emptyList<String>(), TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE))
        }
    }

    /** The files of the database in [directory] that hold the audio mark. */
    private fun marked(directory: Path): List<String> = directory.toFile().listFiles().orEmpty()
        .filter { it.isFile && TestDatabases.containsBytes(it.readBytes(), JobFixtures.MARKER_PROBE) }
        .map { it.name }.sorted()

    /** An erase while a reader holds the log, so that the mark stays in a file; the reader is gone afterwards. */
    private suspend fun eraseBehindReader(temp: TempDatabase, store: JobStore) {
        store.enqueue(ERASED, JobFixtures.MARKER_AUDIO)
        val reader = HeldSnapshot.open(temp.file)
        try {
            store.eraseAccount(ERASED, false)
        } finally {
            HeldSnapshot.release(reader)
        }
        assertFalse("the bytes are still in a file", TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE).isEmpty())
    }

    @Test
    fun `the purge tick empties the log after an erase that found it busy`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            eraseBehindReader(temp, store)
            store.purgeFinished()
            assertEquals("bytes left", emptyList<String>(), TestDatabases.filesHolding(temp, JobFixtures.MARKER_PROBE))
        }
    }

    @Test
    fun `a start after a kill empties the log that a busy erase left`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val copy = Files.createTempDirectory("whisper-killed")
        try {
            runBlocking { eraseBehindReader(temp, store) }
            // The files as a killed process leaves them: copied while the database is open, nothing closed.
            for (name in listOf(temp.file.fileName.toString(), "${temp.file.fileName}-wal")) {
                Files.copy(temp.file.resolveSibling(name), copy.resolve(name))
            }
            assertFalse("the copy must hold the bytes before the start", marked(copy).isEmpty())

            SqliteDatabase.open(copy.resolve(temp.file.fileName).toString()).use {
                assertEquals("bytes left after the start", emptyList<String>(), marked(copy))
            }
        } finally {
            copy.toFile().deleteRecursively()
        }
    }

    @Test
    fun `an account that is gone stores nothing more, also after a later call that says it may stay`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            store.eraseAccount(ERASED, true)
            for (call in 1..2) {
                TestDatabases.expectFailure<AccountGoneException>("upload $call of a gone account") {
                    store.enqueue(ERASED, JobFixtures.audio(1), "sv", KEY)
                }
                assertEquals("a refused upload stores nothing", listOf(0L, 0L, 0L, 0L), counts(temp, ERASED))
                store.eraseAccount(ERASED, false)
            }
            store.enqueue(OTHER, JobFixtures.audio(2))
            assertEquals("another account is taken", 1L, total(temp, "jobs"))
        }
    }

    @Test
    fun `an erase that leaves the account takes its later uploads`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            store.eraseAccount(ERASED, false)
            store.enqueue(ERASED, JobFixtures.audio(1))
            assertEquals("the upload is stored", 1L, total(temp, "jobs"))
        }
    }

    @Test
    fun `an upload that waits behind the erase on the database lane is refused`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            withTimeout(30_000L) {
                val held = CountDownLatch(1)
                val release = CountDownLatch(1)
                // Holds the one lane, so that the erase and the upload are both waiting when it goes on.
                val holder = launch(Dispatchers.Default) {
                    temp.db.transaction {
                        held.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
                assertTrue("the lane must be held", held.await(10, TimeUnit.SECONDS))
                val erase = launch(start = CoroutineStart.UNDISPATCHED) { store.eraseAccount(ERASED, true) }
                val upload = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { store.enqueue(ERASED, JobFixtures.audio(1)) }
                }
                release.countDown()
                holder.join()
                erase.join()

                val failure = upload.await().exceptionOrNull()
                assertTrue("the upload must be refused, got: $failure", failure is AccountGoneException)
                assertEquals("nothing is stored", 0L, total(temp, "jobs"))
            }
        }
    }
}
