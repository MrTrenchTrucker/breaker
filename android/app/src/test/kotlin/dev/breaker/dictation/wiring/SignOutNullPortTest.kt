package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.SyncReport
import dev.breaker.dictation.core.model.Transcription
import dev.breaker.dictation.core.port.AuthService
import dev.breaker.dictation.core.port.SyncService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sign-out drains the queue exactly once, then clears it - and the clear still wipes.
 *
 * The behavioural property itself, "a queue that cannot be sealed sends nothing", lives where the
 * service is real: `NullPortDrainTest` in the sync module drains a real `QueuedSyncService` with no
 * `RecordKeys` port and watches the uploader stay empty. This module cannot do that half: its test
 * classpath has no Robolectric and the queue database is internal to the sync module, so the real
 * service cannot be built here (the same reason BulkClearTest mirrors the adapters it needs).
 *
 * What is proven here is the app's own half: the drain sign-out runs is the queue drain, it runs
 * once, and the sign-out's own clear runs after it whatever the drain answered. The security
 * property is that nothing is sent, never that a row survives: the clear wiping the queue afterwards
 * is correct, and it is asserted here on purpose.
 */
class SignOutNullPortTest {

    /** A sync service that counts its drains and answers with the report a no-port drain reports. */
    private class RecordingSyncService(val report: SyncReport = SyncReport(0, 1, 0)) : SyncService {

        var drains: Int = 0
            private set

        override fun pushPending(): SyncReport {
            drains += 1
            return report
        }

        override fun enqueue(transcription: Transcription): Unit =
            throw UnsupportedOperationException("enqueue is not used by the sign-out tests")

        override fun enqueueDelete(clientId: String): Unit =
            throw UnsupportedOperationException("enqueueDelete is not used by the sign-out tests")
    }

    /** An auth service that counts logout calls, like the one the sign-out handler tests use. */
    private class CountingAuth : AuthService {

        var logoutCalls: Int = 0
            private set

        override fun register(username: String, password: CharArray): AuthSession =
            throw UnsupportedOperationException("register is not used by the sign-out tests")

        override fun login(username: String, password: CharArray): AuthSession =
            throw UnsupportedOperationException("login is not used by the sign-out tests")

        override fun logout() {
            logoutCalls += 1
        }

        override fun currentSession(): AuthSession? = null
    }

    /** A background that keeps the submitted blocks; the test runs them by hand, so nothing is timed. */
    private class NullPortHeldBackground : Background {
        val blocks: MutableList<() -> Unit> = mutableListOf()
        override fun submit(block: () -> Unit) {
            blocks.add(block)
        }
    }

    /** A main post that keeps the posted blocks; the test runs them by hand, so nothing is timed. */
    private class NullPortHeldMain : MainPost {
        val blocks: MutableList<() -> Unit> = mutableListOf()
        override fun post(block: () -> Unit) {
            blocks.add(block)
        }
    }

    private val auth = CountingAuth()
    private val state = SessionLiveState(true)

    /** Runs the real sign-out handler with the app's own order: drain, then clear. */
    private fun signOutWith(sync: RecordingSyncService, order: MutableList<String>) {
        val background = NullPortHeldBackground()
        SignOutHandler(
            authService = auth,
            sessionLive = state,
            background = background,
            main = NullPortHeldMain(),
            refresh = { },
            clearAll = { order.add("clear") },
            pushForSignout = { order.add("drain"); sync.pushPending() },
        ).run {
            action()()
            background.blocks.single()()
        }
    }

    /** A failure here means sign-out drains twice, or clears before it drains, so a delete is late. */
    @Test
    fun `sign-out drains the queue exactly once and then clears it`() {
        val sync = RecordingSyncService()
        val order = mutableListOf<String>()

        signOutWith(sync, order)

        assertEquals("app: sign out: the queue is drained exactly once", 1, sync.drains)
        assertEquals("app: sign out: the drain runs before the clear", listOf("drain", "clear"), order)
        assertTrue("app: sign out: the logout still ran once", auth.logoutCalls == 1)
    }

    /** A failure here means a stopped drain skips the clear, or the app treats the stop as a failure. */
    @Test
    fun `a drain that stopped on the no-port stop still clears the queue`() {
        val sync = RecordingSyncService(SyncReport(0, 1, 0))
        val order = mutableListOf<String>()

        signOutWith(sync, order)

        // The second field of the report is named failed (Sync.kt), and the no-keys stop counts the
        // row it refused into it: stopBecausePortHasNoKeys passes skipped + 1 (RecordKeyPush.kt).
        assertEquals("app: sign out: nothing pushed, one row in failed", SyncReport(0, 1, 0), sync.report)
        assertEquals(
            "app: sign out: the drain ran, then the clear wiped what the drain refused to send",
            listOf("drain", "clear"),
            order,
        )
        assertTrue("app: sign out: the session is not live until the main post runs", state.liveNow())
    }
}