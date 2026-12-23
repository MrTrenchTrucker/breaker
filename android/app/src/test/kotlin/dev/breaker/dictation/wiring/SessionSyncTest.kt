package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The counts Home draws and the step after a sign-in, over a queue that answers or throws. */
class SessionSyncTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val events: MutableList<String> = mutableListOf()
    private val main = ManualMain()
    private val home = Any()

    /** Notes each call in [events]; with [broken] each call throws after that. */
    private inner class NotedQueue(private val broken: Boolean) : PhoneQueue {
        private fun answer(name: String, value: Int): Int {
            events += name
            check(!broken) { "the queue cannot be read" }
            return value
        }

        override fun requeueKeyConflicts(): Int = answer("requeue", 1)
        override fun waitingTakes(): Int = answer("waiting", 3)
        override fun conflictTakes(): Int = answer("refused", 2)
        override fun clearAll() {
            answer("clear", 0)
        }
    }

    private val root: BreakerCompositionRoot by lazy {
        BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
        )
    }

    private fun sync(syncOn: Boolean = true, broken: Boolean = false): SessionSync =
        SessionSync(root, tmp.root, ClearMarkers(tmp.root), NotedQueue(broken), syncOn, main)

    /** A worker whose session gate notes that a drain is asked for; without a session it goes no further. */
    private fun worker(): SyncWorker = makeWorker(gate = {
        events += "drain"
        null
    })

    @Test
    fun `each count comes from its own question to the queue`() {
        root.sessionLive.setLive(true)
        assertEquals(3, sync().waitingTakes())
        assertEquals(2, sync().refusedTakes())
        assertEquals(listOf("waiting", "refused"), events)
    }

    @Test
    fun `with sync off both counts are zero and the queue is not asked`() {
        root.sessionLive.setLive(true)
        assertEquals(0, sync(syncOn = false).waitingTakes())
        assertEquals(0, sync(syncOn = false).refusedTakes())
        assertEquals("app: the queue is opened for a drawing", emptyList<String>(), events)
    }

    @Test
    fun `a phone nobody signed in on names no waiting take and the queue is not asked`() {
        assertFalse("app: a new phone looks signed in", root.sessionLive.liveNow())
        assertEquals(0, sync().waitingTakes())
        assertEquals("app: the queue is opened for a drawing", emptyList<String>(), events)
    }

    @Test
    fun `without a live session the takes of the owner on file are named`() {
        LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)).write(7L)
        assertFalse("app: the phone looks signed in", root.sessionLive.liveNow())
        assertEquals(3, sync().waitingTakes())
    }

    @Test
    fun `a queue that cannot be read counts as empty`() {
        root.sessionLive.setLive(true)
        assertEquals(0, sync(broken = true).waitingTakes())
        assertEquals(0, sync(broken = true).refusedTakes())
    }

    @Test
    fun `after a sign-in the refused takes go back before the drain starts and Home is drawn last`() {
        val sync = sync()
        sync.showHome(home) { events += "draw" }
        sync.sendAfterSignIn { worker() }
        root.rekey.signedIn()
        assertEquals("app: Home is drawn off the main thread", listOf("requeue", "drain"), events)
        main.drain()
        assertEquals(listOf("requeue", "drain", "draw"), events)
    }

    @Test
    fun `a queue that cannot be written does not stop the drain after a sign-in`() {
        sync(broken = true).sendAfterSignIn { worker() }
        root.rekey.signedIn()
        assertEquals(listOf("requeue", "drain"), events)
    }
}
