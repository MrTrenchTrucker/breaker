package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.SealedRecord
import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.RecordKeys
import dev.breaker.dictation.core.port.SyncService
import dev.breaker.dictation.sync.PermanentRefusalException
import dev.breaker.dictation.sync.SyncRunScope
import dev.breaker.dictation.sync.SyncUploader
import dev.breaker.dictation.sync.UploadOutcome
import dev.breaker.shared.api.SyncPush
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What `SyncWorker` does after a run that sent rows and left some in the queue. No later trigger is sure to come,
 * so one delayed run takes them. Refused rows wait for newer keys and are no reason for a run.
 */
class SyncWorkerRowsLeftTest {

    private fun session(): AuthSession? = testSession("token-a")

    /** The pull at the end of a run can take long, and a take saved meanwhile has its trigger swallowed by that run. */
    @Test
    fun `a take saved during a run that sent rows goes out with the one run it arms`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(1, 0), SyncReport(1, 0)) }
        val scheduler = FakeSyncScheduler()
        val background = SyncFakeBackground()
        var queued = 1
        val worker = makeWorker(::session, service, scheduler, background, pendingCount = { queued })
        worker.onSave()
        service.awaitEntered(1)
        worker.onSave()
        drainOnce(service, 1)
        assertEquals("the save during the run starts no run of its own", 1, background.threads.size)
        assertEquals("the take that is left arms one run", listOf(30_000L), scheduler.delays())
        worker.onStart()
        assertEquals("the same session waits for the armed run", 1, background.threads.size)
        queued = 0
        scheduler.firePending()
        drainOnce(service, 2)
        assertEquals("a run that leaves no row arms nothing", emptyList<Long>(), scheduler.delays())
        assertEquals(2, service.callCount)
    }

    /** The real drain answers pushed 1 and failed 0 when the server cannot be reached for the second row. */
    @Test
    fun `rows behind a connection that broke after the first one go out with the one run it arms`() {
        val waiting = mutableListOf("one", "two", "three")
        val sent = mutableListOf<String>()
        val service = object : SyncService {
            override fun enqueue(transcription: Transcription) = Unit
            override fun enqueueDelete(clientId: String) = Unit
            override fun pushPending(): SyncReport {
                val count = if (sent.isEmpty()) 1 else waiting.size
                repeat(count) { sent += waiting.removeAt(0) }
                return SyncReport(count, 0)
            }
        }
        val scheduler = FakeSyncScheduler()
        val background = SyncFakeBackground()
        val worker = SyncWorker(service, background, scheduler, ::session, { waiting.size })
        worker.onSave()
        background.threads.last().join(5_000)
        assertEquals("the first row is on the server", listOf("one"), sent)
        assertEquals("the rows that are left arm one run", listOf(30_000L), scheduler.delays())
        scheduler.firePending()
        background.threads.last().join(5_000)
        assertEquals("the armed run sends the rest", listOf("one", "two", "three"), sent)
        assertEquals("a run that leaves no row arms nothing", emptyList<Long>(), scheduler.delays())
        assertEquals("two runs in all", 2, background.threads.size)
    }

    @Test
    fun `a take refused in an earlier run arms nothing after a run that sent rows`() {
        val rows = mutableListOf(TakeRow("refused", "one"))
        val queue = QueueStandIn(rows, { OneVersionKeys }, { RefusingUploader }, { NoScope })
        val scheduler = FakeSyncScheduler()
        val background = SyncFakeBackground()
        val worker = SyncWorker(queue, background, scheduler, ::session, { queue.liveCount() })
        worker.onSave()
        background.threads.last().join(5_000)
        assertEquals("the server refused the take", 1, queue.conflictTakes())
        assertEquals("a run that only met a refusal arms nothing", emptyList<Long>(), scheduler.delays())
        rows += TakeRow("sent", "two")
        worker.onSave()
        background.threads.last().join(5_000)
        assertEquals("only the refused take is left", listOf("refused"), rows.map { it.id })
        assertEquals("a take refused earlier is no reason for a run", emptyList<Long>(), scheduler.delays())
    }

    private object OneVersionKeys : RecordKeys {
        override fun currentKeyVersion(): Int = 1
        override fun seal(clientId: String, body: ByteArray): SealedRecord = SealedRecord(1, "c2VhbGVk")
        override fun open(clientId: String, keyVersion: Int, encrypted: String): ByteArray? = null
        override fun reseal(clientId: String, keyVersion: Int, encrypted: String): SealedRecord? = null
        override fun convertSealed(clientId: String, sealedBox: ByteArray): SealedRecord? = null
    }

    private object RefusingUploader : SyncUploader {
        override fun upload(push: SyncPush): UploadOutcome {
            if (push.clientId == "refused") throw PermanentRefusalException(409, "conflict")
            return UploadOutcome.CONFIRMED
        }

        override fun delete(clientId: String): UploadOutcome = UploadOutcome.CONFIRMED
    }

    private object NoScope : SyncRunScope {
        override fun begin() = Unit
        override fun end() = Unit
    }
}
