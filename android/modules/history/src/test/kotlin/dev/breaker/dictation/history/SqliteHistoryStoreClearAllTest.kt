package dev.breaker.dictation.history

import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.port.Clock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The account-change clear, run all the way down to real SQL on [DesktopSqlite]: every row goes,
 * whatever its source or its stamp, no tombstone is written for it, and the tombstones already held
 * stay. The control is the count before the clear: it proves the rows were there to be removed.
 */
class SqliteHistoryStoreClearAllTest {

    private val sqlite = DesktopSqlite()
    private val database = JdbcHistoryDatabase(sqlite)
    private val store = SqliteHistoryStore(database, Clock { 1_700_000_000_000L })

    @After
    fun closeDatabase() = sqlite.close()

    private fun note(id: String, source: TranscriptionSource, createdAt: Long) = Transcription(
        id = id, text = "synthetic note", source = source, model = "small.en", durationMs = 500, createdAt = createdAt,
    )

    private fun rawRow(id: String, source: String, createdAt: Long) = TranscriptionRow(
        id = id, text = "synthetic note", source = source, model = "small.en", durationMs = 500, createdAt = createdAt,
    )

    @Test
    fun `clearAll removes every row of every source and writes no tombstone`() {
        store.save(note("local-1", TranscriptionSource.LOCAL, 1_700_000_000_000L))
        store.save(note("server-1", TranscriptionSource.SERVER, 1_700_000_000_001L))
        database.save(rawRow("unknown-1", "martian", 1_700_000_000_002L))
        database.save(rawRow("far-end", "local", Long.MAX_VALUE))
        database.save(rawRow("epoch", "server", 0L))
        store.save(note("doomed", TranscriptionSource.LOCAL, 1_700_000_000_003L))
        assertTrue(store.delete("doomed"))
        assertEquals("control: five rows are held before the clear", 5, store.count())
        assertEquals("control: the user's own delete left one tombstone", 1, database.newestTombstones(100).size)

        assertEquals(5, store.clearAll())

        assertEquals(0, store.count())
        assertTrue(database.newest(Int.MAX_VALUE).isEmpty())
        assertEquals("no tombstone is written for a cleared row", 1, database.newestTombstones(100).size)
        assertTrue("the tombstone already held stays", database.hasTombstone("doomed"))
        assertFalse(database.hasTombstone("local-1"))
    }

    @Test
    fun `clearAll on an empty store removes nothing and is repeatable`() {
        assertEquals(0, store.clearAll())
        store.save(note("one", TranscriptionSource.LOCAL, 1L))
        assertEquals(1, store.clearAll())
        assertEquals(0, store.clearAll())
    }
}
