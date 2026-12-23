package dev.breaker.dictation.sync

import dev.breaker.dictation.core.model.SyncReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a sync run begins and ends, and what a confirmation that arrives after a clear may remove. */
class SyncRunScopeTest {

    /** Writes `begin` and `end` into the shared log. */
    private class RecordingScope(private val log: CallLog) : SyncRunScope {
        var open = false
            private set

        /** When set, begin throws it after it opened. */
        var refusal: RuntimeException? = null

        override fun begin() {
            log.add("begin")
            open = true
            refusal?.let { throw it }
        }

        override fun end() {
            log.add("end")
            open = false
        }
    }

    private val log = CallLog()
    private val scope = RecordingScope(log)
    private val keys = FakeRecordKeys(log).apply { version = 2 }
    private val uploader = ScriptedUploader(log)
    private val probe = ScriptedProbe(true, log)
    private val database = InMemorySyncQueueDatabase(log)
    private val service = QueuedSyncService(
        database = database,
        uploader = uploader,
        probe = probe,
        pullTransport = ScriptedPullTransport { n ->
            log.add("fetch")
            PullTransportResult.Answered(200, migrationPage(listOf(migrationLive(clientId(7), 1, 1, "frame-low")), "n$n"))
        },
        pullSink = RecordingPullSink(),
        recordKeys = keys,
        pendingTransport = ScriptedPending {
            log.add("pending")
            PullTransportResult.Answered(500, "")
        },
        runScope = scope,
    )

    /** Runs [call] and returns the words it added to the log. */
    private fun wordsOf(call: () -> Unit): List<String> {
        val before = log.events.size
        call()
        return log.events.drop(before)
    }

    private fun assertOneRunAround(words: List<String>) {
        assertEquals("android_sync: the run opens before anything else", "begin", words.first())
        assertEquals("android_sync: the run ends after everything else", "end", words.last())
        assertEquals("android_sync: a single begin", 1, words.count { it == "begin" })
        assertEquals("android_sync: a single end", 1, words.count { it == "end" })
    }

    /** A failure here means a part of the drain runs outside the run, so it could use another session. */
    @Test
    fun `the pushes, the delete, the pull, the re-seal and the pending fetch are inside the run`() {
        service.enqueue(aTranscription(clientId(1)))
        service.enqueueDelete(clientId(2))

        val words = wordsOf { service.pushPending() }

        assertOneRunAround(words)
        for (word in listOf("probe", "seal", "upload", "delete", "fetch", "reseal", "pending")) {
            assertTrue("android_sync: $word belongs to the run, got $words", word in words)
        }
    }

    /** A failure here means the pass after a sign-in has no session and re-seals nothing. */
    @Test
    fun `the re-seal pass on demand is a run of its own`() {
        val words = wordsOf { assertEquals(RekeyPassCounts(1, 0), service.finishRekeyPass()) }

        assertOneRunAround(words)
        assertTrue("android_sync: the re-seal belongs to the run", "reseal" in words)
    }

    /** A failure here means an early return or an exception leaves the run open. */
    @Test
    fun `an unreachable server and a broken queue end the run`() {
        service.enqueue(aTranscription(clientId(1)))
        probe.reachable = false
        assertOneRunAround(wordsOf { assertEquals(SyncReport(0, 0), service.pushPending()) })

        probe.reachable = true
        database.failNextHead(IllegalStateException("android_sync: the queue broke"))
        assertOneRunAround(wordsOf { assertNotNull(thrownBy { service.pushPending() }) })
        assertFalse(scope.open)
    }

    /** A failure here means a call that finds the lock taken ends the run of the call that holds it. */
    @Test
    fun `a call that finds a run going neither opens nor ends one`() {
        service.enqueue(aTranscription(clientId(1)))
        var openAfterBusyCalls = false
        uploader.onUpload = {
            assertNull(service.finishRekeyPass())
            assertEquals(SyncReport(0, 0), service.pushPending())
            openAfterBusyCalls = scope.open
        }

        assertOneRunAround(wordsOf { service.pushPending() })
        assertTrue("android_sync: the busy calls must leave the run open", openAfterBusyCalls)
    }

    /** A failure here means a begin that throws keeps the lock, and no later drain ever runs. */
    @Test
    fun `a begin that throws gives the lock back`() {
        service.enqueue(aTranscription(clientId(1)))
        scope.refusal = IllegalStateException("android_sync: no begin")
        assertNotNull(thrownBy { service.pushPending() })
        assertFalse("android_sync: the run is ended", scope.open)
        assertEquals("android_sync: nothing is sent without a run", 0, uploader.calls)

        scope.refusal = null
        assertEquals("android_sync: the next drain sends the row", 1, service.pushPending().pushed)
    }

    /**
     * The queue is cleared and filled for another person while the push of the first row is on its way.
     * A failure here means the confirmation of that push removes a row of the other person.
     */
    private fun assertLateConfirmationSpares(queue: SyncQueueDatabase) {
        val sender = ScriptedUploader()
        val subject = QueuedSyncService(
            database = queue,
            uploader = sender,
            probe = ScriptedProbe(true),
            recordKeys = FakeRecordKeys().apply { version = 1 },
        )
        subject.enqueue(aTranscription(clientId(1)))
        subject.enqueue(aTranscription(clientId(2)))
        sender.onUpload = {
            subject.clearAll()
            subject.enqueue(aTranscription(clientId(8)))
            subject.enqueue(aTranscription(clientId(9)))
        }

        subject.pushPending()

        assertEquals("android_sync: the run sends no row of the other person", listOf(clientId(1)), sender.received.map { it.clientId })
        assertTrue("android_sync: the first row of the other person stays", subject.isQueued(clientId(8)))
        assertTrue("android_sync: the second row of the other person stays", subject.isQueued(clientId(9)))
    }

    @Test
    fun `a confirmation after a clear removes no row of the next person`() {
        assertLateConfirmationSpares(InMemorySyncQueueDatabase())
    }

    @Test
    fun `a confirmation after a clear removes no row of the next person on the real SQL`() {
        val sqlite = DesktopSqlite()
        try {
            assertLateConfirmationSpares(JdbcSyncQueueDatabase(sqlite))
        } finally {
            sqlite.close()
        }
    }
}
