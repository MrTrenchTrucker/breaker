package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.UserRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for `SyncWorker`'s parked-row signal via `onParked`.
 * New behavior: report EVERY drain with parked > 0 (per-drain count, not a total).
 * C2: called for every drain with parked > 0; NOT called when parked == 0;
 * not called again for the same drain; throwing callback caught, drain result unchanged;
 * callback never arms a retry; stop() before drain finishes does not call onParked.
 */
class SyncWorkerParkedSignalTest {

    private var sessionToken = "token-a"

    private fun currentSessionGate(): AuthSession? = testSession(sessionToken)

    private fun worker(
        gate: () -> AuthSession? = ::currentSessionGate,
        service: FakeSyncService = FakeSyncService(),
        scheduler: FakeSyncScheduler = FakeSyncScheduler(),
        background: SyncFakeBackground = SyncFakeBackground(),
        pendingCount: () -> Int = { 0 },
        onParked: (Int) -> Unit = {},
    ): SyncWorker = makeWorker(gate, service, scheduler, background, pendingCount, onParked)

    /** (a) A drain reporting parked 2 calls onParked(2). */
    @Test
    fun `drain with parked 2 calls onParked with per-drain count`() {
        val service = FakeSyncService().apply { reports += SyncReport(0, 0, 2) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it })
        worker.onSave()
        drainOnce(service, 1)
        assertEquals("onParked called once with per-drain parked count", listOf(2), parkedCalls)
    }

    /** (b) A second drain with parked 2 ALSO calls onParked(2) (every parked>0 drain reports). */
    @Test
    fun `second drain with same parked count also calls onParked`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(0, 0, 2), SyncReport(0, 0, 2)) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it })
        worker.onSave()
        drainOnce(service, 1)
        worker.onSave() // parked-only drain arms nothing; use onSave to trigger next
        drainOnce(service, 2)
        assertEquals("onParked called for each parked>0 drain", listOf(2, 2), parkedCalls)
    }

    /** (c) A drain with parked 1 calls onParked(1). */
    @Test
    fun `drain with lower parked count calls onParked with its per-drain count`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(0, 0, 2), SyncReport(0, 0, 1)) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it })
        worker.onSave()
        drainOnce(service, 1)
        worker.onSave() // parked-only drain arms nothing; use onSave to trigger next
        drainOnce(service, 2)
        assertEquals("onParked called with per-drain count for each drain", listOf(2, 1), parkedCalls)
    }

    /** (d) A drain with parked 3 calls onParked(3). */
    @Test
    fun `drain with higher parked count calls onParked with its per-drain count`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(0, 0, 2), SyncReport(0, 0, 3)) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it })
        worker.onSave()
        drainOnce(service, 1)
        worker.onSave() // parked-only drain arms nothing; use onSave to trigger next
        drainOnce(service, 2)
        assertEquals("onParked called with per-drain count for each drain", listOf(2, 3), parkedCalls)
    }

    /** (e) Reset: parked 0 does not call, then parked 2 calls onParked(2). */
    @Test
    fun `parked zero does not call then parked 2 calls onParked`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(0, 0, 2), SyncReport(0, 0, 0), SyncReport(0, 0, 2)) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it })
        worker.onSave()
        drainOnce(service, 1)
        worker.onSave() // parked-only drain arms nothing; use onSave to trigger next
        drainOnce(service, 2) // parked=0 -> no call
        worker.onSave()
        drainOnce(service, 3)
        assertEquals("onParked not called for parked=0, called for parked=2", listOf(2, 2), parkedCalls)
    }

    /** (f) A throwing callback: the drain still finishes, the backoff behaviour is the same as without a callback. */
    @Test
    fun `throwing callback is caught and drain result unchanged`() {
        // First report: pushed=0, failed=1, parked=2 -> callback throws, but drain fails and arms 30s backoff
        val service = FakeSyncService().apply { reports += SyncReport(0, 1, 2) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(
            service = service,
            scheduler = scheduler,
            onParked = { parkedCalls += it; throw RuntimeException("callback boom") }
        )
        worker.onSave()
        drainOnce(service, 1)
        // First drain: parked 2 -> callback throws, but drain finishes and arms 30s backoff (failed=1)
        assertEquals("onParked called once before throw", listOf(2), parkedCalls)
        assertEquals("30s backoff armed after throwing callback", listOf(30_000L), scheduler.delays())
        assertEquals("one drain total", 1, service.callCount)
    }

    /** (g) The callback itself never arms a retry: a drain with pushed 0, failed 0, parked 2 and pendingCount 0 arms NOTHING. */
    @Test
    fun `callback never arms a retry`() {
        val service = FakeSyncService().apply { reports += SyncReport(0, 0, 2) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it }, pendingCount = { 0 })
        worker.onSave()
        drainOnce(service, 1)
        assertEquals("onParked called", listOf(2), parkedCalls)
        assertEquals("no retry armed when pushed=0 failed=0 parked=2 pending=0", 0, scheduler.delayed.size)
        assertEquals("no runSoon either", 0, scheduler.soon.size)
    }

    /** (i) A row can be parked because the keys changed during the drain: without a run it waits for the next save. */
    @Test
    fun `a drain that sent rows and parked one arms one run and the next one ends idle`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(1, 0, 1), SyncReport(0, 0)) }
        val scheduler = FakeSyncScheduler()
        val worker = worker(service = service, scheduler = scheduler)
        worker.onSave()
        drainOnce(service, 1)
        assertEquals("a park beside a push arms one run", listOf(30_000L), scheduler.delays())
        scheduler.firePending()
        drainOnce(service, 2)
        assertEquals("a run with nothing to do arms nothing", 0, scheduler.delayed.size)
        assertEquals(2, service.callCount)
    }

    /** (j) A sign-in puts parked rows back itself, so its trigger does not wait for the armed run. */
    @Test
    fun `a new session does not wait for the run a park armed`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(1, 0, 1), SyncReport(1, 0)) }
        val scheduler = FakeSyncScheduler()
        val worker = worker(service = service, scheduler = scheduler)
        worker.onSave()
        drainOnce(service, 1)
        val armed = scheduler.delayed.last().handle
        sessionToken = "token-b"
        worker.onStart()
        assertTrue("the armed run is cancelled", armed.cancelled)
        drainOnce(service, 2)
        assertEquals(2, service.callCount)
    }

    /** (k) After a sign-out the takes stay queued and the armed run finds no session: the next sign-in must not wait for it. */
    @Test
    fun `a sign-in after a run without a session does not wait for the armed run`() {
        val service = FakeSyncService().apply { reports += listOf(SyncReport(0, 1), SyncReport(0, 0)) }
        val scheduler = FakeSyncScheduler()
        val background = SyncFakeBackground()
        var session: AuthSession? = testSession("token-a")
        val worker = makeWorker({ session }, service, scheduler, background, pendingCount = { 1 })
        worker.onSave()
        drainOnce(service, 1)
        session = null
        scheduler.firePending()
        background.threads.last().join(5_000)
        assertEquals("the run without a session arms the next step", listOf(60_000L), scheduler.delays())
        assertEquals("a run without a session sends nothing", 1, service.callCount)
        session = testSession("token-b")
        worker.onStart()
        drainOnce(service, 2)
        assertEquals("the sign-in sends at once", 2, service.callCount)
        assertEquals("one run is armed, at the first step", listOf(30_000L), scheduler.delays())
        worker.onStart()
        assertEquals("the same session waits for its armed run", listOf(30_000L), scheduler.delays())
        assertEquals("the same session starts no run of its own", 3, background.threads.size)
    }

    /** (l) The run a park armed belongs to its session: a start of the same session neither cancels nor doubles it. */
    @Test
    fun `the same session waits for the run a park armed`() {
        val service = FakeSyncService().apply { reports += SyncReport(1, 0, 1) }
        val scheduler = FakeSyncScheduler()
        val background = SyncFakeBackground()
        val worker = worker(service = service, scheduler = scheduler, background = background)
        worker.onSave()
        drainOnce(service, 1)
        worker.onStart()
        assertEquals("the armed run stays", listOf(30_000L), scheduler.delays())
        assertEquals("the start adds no run", 1, background.threads.size)
    }

    /** (h) stop(): a worker stopped before the drain finishes does not call onParked. */
    @Test
    fun `stopped worker does not call onParked`() {
        val service = FakeSyncService().apply { reports += SyncReport(0, 0, 2) }
        val scheduler = FakeSyncScheduler()
        var parkedCalls = mutableListOf<Int>()
        val worker = worker(service = service, scheduler = scheduler, onParked = { parkedCalls += it })
        worker.onSave()
        service.awaitEntered(1)
        worker.stop() // stop before releasing the drain
        service.release(1)
        service.awaitFinished(1)
        service.threadOf(1)?.join(5_000)
        assertEquals("onParked not called when worker stopped before drain finished", emptyList<Int>(), parkedCalls)
        assertEquals("pushPending was still called (drain ran)", 1, service.callCount)
    }
}
