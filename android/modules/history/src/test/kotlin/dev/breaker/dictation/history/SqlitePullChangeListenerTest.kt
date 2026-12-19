package dev.breaker.dictation.history

import dev.breaker.dictation.core.port.HistoryChangeListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A listener on the store is told once for each pulled change that altered a row, and reads the row back when it is told. */
internal class SqlitePullChangeListenerTest : SqliteHistoryStoreTestBase() {

    /** Counts the calls, and keeps the ids the store held when the last call came. */
    private inner class Counter : HistoryChangeListener {
        var calls = 0
        var idsSeen: List<String> = emptyList()

        override fun onHistoryChanged() {
            calls++
            idsSeen = store.list(10).map { it.id }
        }
    }

    @Test
    fun `a pulled row that is stored tells each listener once`() {
        val first = Counter()
        val second = Counter()
        store.addChangeListener(first)
        store.addChangeListener(second)

        assertTrue(typed().applyRemoteRow(aTranscription(id = "p-1")))

        assertEquals(1, first.calls)
        assertEquals(1, second.calls)
    }

    @Test
    fun `a listener is told after the pulled row can be read back`() {
        val listener = Counter()
        store.addChangeListener(listener)

        typed().applyRemoteRow(aTranscription(id = "p-1"))

        assertEquals(listOf("p-1"), listener.idsSeen)
    }

    @Test
    fun `a pulled row refused by a tombstone tells no listener`() {
        val listener = Counter()
        store.addChangeListener(listener)
        typed().applyRemoteDelete(id = "p-1", deletedAt = nowMillis)
        assertEquals("the delete for an id never held tells no listener", 0, listener.calls)

        assertFalse(typed().applyRemoteRow(aTranscription(id = "p-1")))

        assertEquals(0, listener.calls)
    }

    @Test
    fun `a pulled delete that removes a held row tells each listener once`() {
        val listener = Counter()
        store.addChangeListener(listener)
        store.save(aTranscription(id = "p-1"))

        assertTrue(typed().applyRemoteDelete(id = "p-1", deletedAt = nowMillis))

        assertEquals(1, listener.calls)
        assertEquals(emptyList<String>(), listener.idsSeen)
    }

    @Test
    fun `a pulled delete for a row this device never held tells no listener`() {
        val listener = Counter()
        store.addChangeListener(listener)

        assertFalse(typed().applyRemoteDelete(id = "never-here", deletedAt = nowMillis))

        assertEquals(0, listener.calls)
    }

    @Test
    fun `a removed listener is not told about a pulled change`() {
        val listener = Counter()
        store.addChangeListener(listener)
        store.removeChangeListener(listener)

        typed().applyRemoteRow(aTranscription(id = "p-1"))

        assertEquals(0, listener.calls)
    }
}
