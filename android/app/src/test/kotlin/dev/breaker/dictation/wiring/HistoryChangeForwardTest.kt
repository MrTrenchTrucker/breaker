package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.HistoryChangeListener
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.core.port.SyncService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two store wrappers the app puts between the history view and the database pass a change listener through to the store underneath. */
class HistoryChangeForwardTest {

    /** A store that holds listeners and tells them when the test asks. */
    private class ListeningStore : HistoryStore {
        val listeners = mutableListOf<HistoryChangeListener>()

        override fun save(transcription: Transcription) = Unit
        override fun list(limit: Int): List<Transcription> = emptyList()
        override fun delete(id: String): Boolean = false

        override fun addChangeListener(listener: HistoryChangeListener) {
            listeners += listener
        }

        override fun removeChangeListener(listener: HistoryChangeListener) {
            listeners -= listener
        }

        fun change() {
            listeners.toList().forEach { it.onHistoryChanged() }
        }
    }

    private class CountingListener : HistoryChangeListener {
        var calls = 0
        override fun onHistoryChanged() {
            calls++
        }
    }

    private class FakeSyncService : SyncService {
        override fun enqueue(transcription: Transcription) = Unit
        override fun enqueueDelete(clientId: String) = Unit
        override fun pushPending(): SyncReport = SyncReport(0, 0)
    }

    private class InlineBackground : Background {
        override fun submit(block: () -> Unit) = Unit
    }

    private class IdleScheduler : SyncScheduler {
        override fun runSoon(block: () -> Unit) = Unit
        override fun runAfter(delayMs: Long, block: () -> Unit): SyncScheduler.Handle =
            object : SyncScheduler.Handle { override fun cancel() = Unit }
    }

    private fun decoratorOver(inner: HistoryStore): SyncingHistoryStore = SyncingHistoryStore(
        inner = inner,
        syncService = FakeSyncService(),
        worker = SyncWorker(
            service = FakeSyncService(),
            background = InlineBackground(),
            scheduler = IdleScheduler(),
            sessionGate = { null },
        ),
    )

    @Test
    fun `the sync decorator passes a listener to the store it wraps`() {
        val inner = ListeningStore()
        val listener = CountingListener()
        decoratorOver(inner).addChangeListener(listener)

        inner.change()

        assertEquals(1, listener.calls)
    }

    @Test
    fun `the sync decorator passes a removal to the store it wraps`() {
        val inner = ListeningStore()
        val decorated = decoratorOver(inner)
        val listener = CountingListener()
        decorated.addChangeListener(listener)
        decorated.removeChangeListener(listener)

        inner.change()

        assertEquals(0, listener.calls)
        assertTrue("the wrapped store kept a listener after its removal", inner.listeners.isEmpty())
    }

}
