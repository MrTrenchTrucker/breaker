package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.db.Disk
import dev.breaker.server.syncapi.db.SqliteDatabase
import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TestDatabases
import dev.breaker.server.syncapi.db.clearOldBytes
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The free disk asked for before the rebuild, in the database's folder. */
internal class OldBytesRoomTest : OldBytesFixtures() {

    private fun size(temp: TempDatabase): Long {
        val log = temp.directory.resolve("sync-api.db-wal")
        return Files.size(temp.file) + if (Files.exists(log)) Files.size(log) else 0L
    }

    /** Skipped with one line and no mark; the next start on a disk with room does it. */
    private fun skippedThenDone(temp: TempDatabase, disk: Disk) {
        runBlocking { clearOldBytes(temp.db, temp.file.toString(), disk) }
        assertEquals(0L, marks(temp))
        assertEquals("$lines", 1, lines.size)
        runBlocking { clearOldBytes(temp.db, temp.file.toString()) }
        assertEquals(1L, marks(temp))
    }

    @Test
    fun `less than 2,4 times the size in the database folder is too little`() {
        val temp = oldFile()
        skippedThenDone(temp, FakeDisk(temp.directory, databaseFree = size(temp) * 12 / 5 - 1))
    }

    @Test
    fun `exactly the room asked for is enough`() {
        val temp = oldFile()
        val disk = FakeDisk(temp.directory, databaseFree = size(temp) * 12 / 5)
        runBlocking { clearOldBytes(temp.db, temp.file.toString(), disk) }
        assertEquals(1L, marks(temp))
    }

    @Test
    fun `the log counts to the size`() {
        val folder = logOnlyFiles()
        val file = folder.resolve("old.db")
        SqliteDatabase.open(file.toString()).use { db ->
            // Room for more than 2,4 times the one page of the .db, and far too little for the log.
            val disk = FakeDisk(folder, databaseFree = 1_000_000)
            runBlocking {
                clearOldBytes(db, file.toString(), disk)
                db.transaction { assertEquals(0L, marks(it)) }
            }
            assertEquals(1, lines.size)
        }
    }

    @Test
    fun `one byte over 64 MiB is not cleared`() {
        val temp = oldFile()
        val over = 64L * 1024 * 1024 + 1
        runBlocking { clearOldBytes(temp.db, temp.file.toString(), FakeDisk(temp.directory), measure = { over }) }
        assertEquals(0L, marks(temp))
        assertEquals("$lines", 1, lines.size)
        assertTrue("$lines", "65 MiB, over the limit of 64 MiB" in lines.single())
        assertTrue("$lines", "nothing is wrong" in lines.single())
        assertTrue("nothing is touched", holds(temp.directory))
        val kept = inTransaction(temp) { TestDatabases.longs(it, "SELECT count(*) FROM signin_attempts").single() }
        assertEquals(KEPT_ROWS.toLong(), kept)
    }

    @Test
    fun `exactly 64 MiB is cleared`() {
        val temp = oldFile()
        val exactly = 64L * 1024 * 1024
        runBlocking { clearOldBytes(temp.db, temp.file.toString(), FakeDisk(temp.directory), measure = { exactly }) }
        assertEquals(1L, marks(temp))
        assertFalse(holds(temp.directory))
        assertTrue("$lines", lines.isEmpty())
    }

    @Test
    fun `the log counts to the size cap`() {
        val folder = logOnlyFiles()
        val file = folder.resolve("old.db")
        SqliteDatabase.open(file.toString()).use { db ->
            // The one page of the .db is under this cap; with the log it is over it.
            runBlocking {
                clearOldBytes(db, file.toString(), largest = 1_000_000)
                db.transaction { assertEquals(0L, marks(it)) }
            }
            assertEquals("$lines", 1, lines.size)
            assertTrue("$lines", "over the limit" in lines.single())
        }
    }
}
