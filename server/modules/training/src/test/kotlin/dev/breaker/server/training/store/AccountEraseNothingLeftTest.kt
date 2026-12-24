package dev.breaker.server.training.store

import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.server.training.http.AccountEraser
import dev.breaker.server.training.http.TrainingApi
import dev.breaker.server.training.trainer.NoTrainer
import dev.breaker.server.training.worker.TrainingWorker
import dev.breaker.server.training.worker.eraseEverything
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingKind
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A number nothing else in the database has, and a second account made after it. */
private const val GONE = 7_340_017L
private const val STAYS = 7_340_018L
private const val MARKER = "clip-of-account-7340017"

/**
 * After the erase of an account that is gone for good it is looked for in every table and every column,
 * the list of tables read from the database itself. No table may name it.
 */
class AccountEraseNothingLeftTest {
    private val folder: File = Files.createTempDirectory("erase-left").toFile()
    private val file = File(folder, "training.db")
    private val db = TrainingDatabase.open(file.path)
    private val store = TrainingStore(db)
    private val worker = TrainingWorker(store, NoTrainer, File(folder, "work"))

    @After
    fun close() {
        db.close()
        folder.deleteRecursively()
    }

    private fun fill() = runBlocking {
        for (account in listOf(GONE, STAYS)) {
            val bytes = (if (account == GONE) MARKER else "clip-of-another").repeat(400).toByteArray()
            store.putSample(account, TrainingKind.WAKE, "w1", bytes)
            store.startJob(account)
            store.finishDone(store.claimNext()!!, bytes, "ab".repeat(32), 1)
        }
        store.startJob(GONE)
        store.startJob(STAYS)
    }

    /** "table.column" of every value that names the account: a number by value, text and bytes by content. */
    private fun hits(): List<String> = runBlocking {
        db.transaction { c ->
            val tables = c.createStatement().use { s ->
                s.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { r ->
                    val out = ArrayList<String>()
                    while (r.next()) out.add(r.getString(1))
                    out
                }
            }
            val found = ArrayList<String>()
            for (table in tables) {
                c.createStatement().use { s ->
                    s.executeQuery("SELECT rowid AS row_no, * FROM \"$table\"").use { r ->
                        while (r.next()) {
                            for (i in 2..r.metaData.columnCount) {
                                val named = when (val value = r.getObject(i)) {
                                    is Number -> value.toLong() == GONE
                                    is String -> value.contains(GONE.toString())
                                    is ByteArray -> String(value, Charsets.ISO_8859_1).contains(GONE.toString())
                                    else -> false
                                }
                                if (named) found.add("$table.${r.metaData.getColumnName(i)}")
                            }
                        }
                    }
                }
            }
            found.distinct().sorted()
        }
    }

    private fun onDisk(): Boolean = listOf(file, File(file.path + "-wal"))
        .filter { it.exists() }
        .any { String(it.readBytes(), Charsets.ISO_8859_1).contains(MARKER) }

    @Test
    fun no_table_and_no_column_names_the_erased_account() = runBlocking {
        fill()
        val before = hits()
        for (column in listOf("accounts.account_id", "samples.account_id", "samples.bytes", "jobs.account_id", "models.bytes")) {
            assertTrue("the search must see $column before the erase: $before", column in before)
        }
        assertTrue(eraseEverything(store, worker, GONE, true))
        assertEquals(emptyList<String>(), hits())
    }

    /** A second connection that holds a read, so that the log cannot be emptied while [block] runs. */
    private suspend fun whileAReaderHoldsTheLog(block: suspend () -> Unit) {
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { reader ->
            reader.autoCommit = false
            reader.createStatement().use { s -> s.executeQuery("SELECT COUNT(1) FROM samples").use { it.next() } }
            block()
            reader.rollback()
        }
    }

    private suspend fun ApplicationTestBuilder.erase(gone: Boolean): HttpResponse =
        client.post("/internal/v1/account-erase") {
            header("X-Service-Key", "key")
            setBody("""{"account_id":$GONE,"gone":$gone}""")
        }

    private fun overHttp(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val eraser = AccountEraser("key") { id, gone -> eraseEverything(store, worker, id, gone) }
        application { TrainingApi(store, eraser = eraser).install(this) }
        block()
    }

    @Test
    fun with_gone_true_a_held_log_is_503_and_the_same_call_later_is_200_and_empties_it() {
        fill()
        overHttp {
            whileAReaderHoldsTheLog {
                assertEquals(HttpStatusCode.ServiceUnavailable, erase(true).status)
                assertEquals("the rows are gone already", emptyList<String>(), hits())
                assertTrue("control: the reader kept the log from being emptied", onDisk())
            }
            val again = erase(true)
            assertEquals(HttpStatusCode.OK, again.status)
            assertEquals("""{"status":"erased"}""", again.bodyAsText())
            assertFalse(onDisk())
        }
    }

    @Test
    fun with_gone_false_a_held_log_is_200_and_the_next_call_empties_it() {
        fill()
        overHttp {
            whileAReaderHoldsTheLog {
                assertEquals(HttpStatusCode.OK, erase(false).status)
                assertTrue("control: the reader kept the log from being emptied", onDisk())
            }
            assertEquals(HttpStatusCode.OK, erase(false).status)
            assertFalse(onDisk())
        }
    }

    private suspend fun busyTimeout(): Int = db.transaction { c ->
        c.createStatement().use { s -> s.executeQuery("PRAGMA busy_timeout").use { r -> r.next(); r.getInt(1) } }
    }

    @Test
    fun with_a_held_log_the_erase_answers_inside_two_seconds_and_the_usual_wait_is_back() = runBlocking {
        fill()
        val usual = busyTimeout()
        assertEquals("the connection's own wait", 5000, usual)
        whileAReaderHoldsTheLog {
            val start = System.nanoTime()
            assertFalse(eraseEverything(store, worker, GONE, true))
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue("the answer took $millis ms", millis < 2_000)
            assertTrue("control: the log is busy", onDisk())
        }
        assertEquals(usual, busyTimeout())
    }

    @Test
    fun no_sample_bytes_stay_in_the_database_file_or_its_log() = runBlocking {
        fill()
        assertTrue("the search must find the bytes before the erase", onDisk())
        assertTrue(eraseEverything(store, worker, GONE, true))
        assertFalse(onDisk())
    }

    /** Every row of every table as text, the list of tables read from the database itself. */
    private fun everyRow(): List<String> = runBlocking {
        db.transaction { c ->
            val names = c.createStatement().use { s ->
                s.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").use { r ->
                    buildList { while (r.next()) add(r.getString(1)) }
                }
            }
            names.flatMap { table ->
                c.createStatement().use { s ->
                    s.executeQuery("SELECT * FROM \"$table\"").use { r ->
                        buildList {
                            while (r.next()) add(table + (1..r.metaData.columnCount).joinToString { r.getString(it).orEmpty() })
                        }
                    }
                }
            }
        }
    }

    @Test
    fun a_job_that_began_before_a_final_erase_stores_nothing(): Unit = runBlocking {
        fill()
        val job = store.claimNext()!!
        assertEquals("the job in hand is of the account to erase", GONE, job.accountId)
        assertTrue(eraseEverything(store, worker, GONE, true))
        val before = everyRow()
        assertFalse(store.finishDone(job, ByteArray(8) { 1 }, "ab".repeat(32), 1))
        store.finishFailed(job, TrainingJobFailure.TRAINING_ERROR)
        assertEquals("no row of any table changed", before, everyRow())
        assertEquals(emptyList<String>(), hits())
    }

    @Test
    fun a_job_whose_row_is_gone_stores_nothing_even_when_the_generation_fits(): Unit = runBlocking {
        fill()
        val job = store.claimNext()!!
        assertTrue(eraseEverything(store, worker, GONE, true))
        db.transaction { c ->
            c.prepareStatement("INSERT INTO accounts (account_id, generation) VALUES (?, ?)").use { s ->
                s.setLong(1, GONE)
                s.setLong(2, job.generation)
                s.executeUpdate()
            }
        }
        val before = everyRow()
        assertFalse(store.finishDone(job, ByteArray(8) { 1 }, "ab".repeat(32), 1))
        assertFalse("no model of the erased account", "models.account_id" in hits())
        assertEquals(before, everyRow())
    }
}
