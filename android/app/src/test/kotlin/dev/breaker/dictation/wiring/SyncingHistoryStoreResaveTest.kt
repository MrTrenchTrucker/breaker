package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.core.port.SyncService
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Proves the resave wiring in [SyncingHistoryStore]: the value the inner store reports from
 * [HistoryStore.saveReportingResave] — whether the save cleared the user's own delete tombstone —
 * rides the [SyncService.enqueue] call as its resave argument. A save that cleared the tombstone
 * queues the row with the flag; a save that did not queues it without. The fakes here override the
 * two-argument enqueue and [HistoryStore.saveReportingResave] so the flag is observable; the
 * single-argument fakes in SyncingHistoryStoreTest drop it at the port default.
 */
class SyncingHistoryStoreResaveTest {

    @Test
    fun `a save that cleared the user tombstone queues the row with the resave flag`() {
        val inner = RecordingHistoryStore(resaveReturns = true)
        val service = RecordingSyncService()
        val store = SyncingHistoryStore(inner = inner, syncService = service, worker = idleWorker(service))
        store.save(transcription("t-resave"))
        assertEquals("the resave flag rides the enqueue", listOf(true), service.resaveFlags)
        assertEquals("the row is queued", listOf("t-resave"), service.enqueuedIds)
    }

    @Test
    fun `a save that did not clear the user tombstone queues the row without the resave flag`() {
        val inner = RecordingHistoryStore(resaveReturns = false)
        val service = RecordingSyncService()
        val store = SyncingHistoryStore(inner = inner, syncService = service, worker = idleWorker(service))
        store.save(transcription("t-plain"))
        assertEquals("no resave flag when the tombstone was not cleared", listOf(false), service.resaveFlags)
        assertEquals("the row is queued", listOf("t-plain"), service.enqueuedIds)
    }

    private fun transcription(id: String): Transcription =
        Transcription(
            id = id,
            text = "text-$id",
            source = TranscriptionSource.LOCAL,
            model = "m",
            durationMs = 0,
            createdAt = 0,
        )

    /** A worker whose session gate is always null, so a save never starts a drain. */
    private fun idleWorker(service: SyncService): SyncWorker =
        SyncWorker(
            service = service,
            background = NoOpBackground,
            scheduler = NoOpScheduler,
            sessionGate = { null },
        )

    /** HistoryStore that reports a chosen resave value and records every save. */
    private class RecordingHistoryStore(private val resaveReturns: Boolean) : HistoryStore {
        val savedIds = mutableListOf<String>()

        override fun save(transcription: Transcription) {
            savedIds += transcription.id
        }

        override fun saveReportingResave(transcription: Transcription): Boolean {
            savedIds += transcription.id
            return resaveReturns
        }

        override fun list(limit: Int): List<Transcription> = emptyList()

        override fun delete(id: String): Boolean = false
    }

    /** SyncService that records the resave argument of the two-argument enqueue. */
    private class RecordingSyncService : SyncService {
        val enqueuedIds = mutableListOf<String>()
        val resaveFlags = mutableListOf<Boolean>()

        override fun enqueue(transcription: Transcription) {
            enqueuedIds += transcription.id
        }

        override fun enqueue(transcription: Transcription, resaveAfterLocalDelete: Boolean) {
            enqueuedIds += transcription.id
            resaveFlags += resaveAfterLocalDelete
        }

        override fun enqueueDelete(clientId: String) {}

        override fun pushPending(): SyncReport = SyncReport(0, 0)
    }

    private object NoOpBackground : Background {
        override fun submit(block: () -> Unit) {}
    }

    private object NoOpScheduler : SyncScheduler {
        override fun runSoon(block: () -> Unit) {}

        override fun runAfter(delayMs: Long, block: () -> Unit): SyncScheduler.Handle = NoOpHandle

        private object NoOpHandle : SyncScheduler.Handle {
            override fun cancel() {}
        }
    }
}
