package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.ChangePasswordControl
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The change-password joint through the real root: the root's auth service gives a changer, and a submit through the
 * handler that the mount would build reaches that service. The fakes are the rekey-through-root ones: the sign-in and
 * key transports, the software key, real files in a temporary folder. The change endpoint is answered only where a
 * test says so; the other tests send no change request at all.
 */
class ChangePasswordThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val crypto = HrFakeCrypto()
    private val idleHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val loginHttp = hrLoginHttp()

    private fun root(http: AuthHttp): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> http },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> idleHttp },
            logoutHttp = { _ -> idleHttp },
            cryptoService = { crypto },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    /** Stores the keys at version 3 with the previous data key at version 2 still held, as an unfinished re-key leaves them. */
    private fun holdPreviousKey(built: BreakerCompositionRoot) {
        built.credentialVault.saveKeys(
            AccountKeys(
                DataEncryptionKey(ByteArray(32) { (it + 10).toByte() }),
                BoxPrivateKey(ByteArray(32) { (it + 100).toByte() }),
            ),
            3,
            PreviousKeySlot.Set(2, ByteArray(32) { (it + 70).toByte() }),
        )
    }

    /** The sign-in transports, with the change endpoint answered with [status] and [body]; all else goes to [inner]. */
    private fun answeringChange(inner: AuthHttp, status: Int, body: ByteArray): AuthHttp =
        AuthHttp { request: AuthHttpRequest ->
            if (request.url.contains("/v1/auth/change-password")) {
                AuthHttpReply(status, body)
            } else {
                inner.send(request)
            }
        }

    /** A control that records each answer in order into [events]. */
    private class RootControl(private val events: MutableList<String>) : ChangePasswordControl {
        override fun refresh() {
            events += "refresh"
        }

        override fun busy() {
            events += "busy"
        }

        override fun held() {
            events += "held"
        }

        override fun done() {
            events += "done"
        }

        override fun failed(line: String?) {
            events += "failed:$line"
        }

        override fun wrongCurrent() {
            events += "wrongCurrent"
        }

        override fun signInAgain() {
            events += "signInAgain"
        }
    }

    /** A main post that runs its block at once. */
    private class InlineMain : MainPost {
        override fun post(block: () -> Unit) {
            block()
        }
    }

    /** A background that runs its block at once, on the calling thread. */
    private class InlineBackground : Background {
        override fun submit(block: () -> Unit) {
            block()
        }
    }

    @Test
    fun `the root's auth service is the server service and gives a change-password changer`() {
        val built = root(keysSettlingHttp(loginHttp, 3))
        assertTrue(
            "wiring: change password: the root's auth service must be the server service",
            built.authService is ServerAuthService,
        )
        assertTrue(
            "wiring: change password: the server service must give a changer",
            changerOf(built.authService) != null,
        )
    }

    @Test
    fun `with no stored session the change submit answers sign in again once and never runs the finish`() {
        val built = root(keysSettlingHttp(loginHttp, 3))
        val events = mutableListOf<String>()
        val ran = AtomicInteger()
        val handler = ChangePasswordSubmitHandler(
            changerOf(built.authService)!!,
            finish = { ran.incrementAndGet() },
            main = InlineMain(),
            background = InlineBackground(),
        )
        handler.control = RootControl(events)
        val current = "old-pw".toCharArray()
        val replacement = "new-password".toCharArray()
        handler.submit(current, replacement)

        assertEquals(
            "wiring: change password: no stored session must answer sign in again once and nothing else",
            listOf("signInAgain"),
            events,
        )
        assertEquals("wiring: change password: the finish must not run after no session", 0, ran.get())
        assertTrue("wiring: change password: the current array must be zero", current.all { it == '\u0000' })
        assertTrue("wiring: change password: the replacement array must be zero", replacement.all { it == '\u0000' })
    }

    @Test
    fun `a done change after a sign-in answers done once and runs the finish once after it`() {
        val built = root(answeringChange(keysSettlingHttp(loginHttp, 3), 200, """{"key_version":4}""".toByteArray()))
        built.authService.login("ada", "pw".toCharArray())
        val events = mutableListOf<String>()
        val handler = ChangePasswordSubmitHandler(
            changerOf(built.authService)!!,
            finish = { events += "finish" },
            main = InlineMain(),
            background = InlineBackground(),
        )
        handler.control = RootControl(events)
        handler.submit("pw".toCharArray(), "new-password".toCharArray())

        assertEquals(
            "wiring: change password: a done change must answer done, then run the finish once",
            listOf("done", "finish"),
            events,
        )
    }

    @Test
    fun `a held previous key on a change answers held and never runs the finish`() {
        val built = root(keysSettlingHttp(loginHttp, 3))
        holdPreviousKey(built)
        built.authService.login("ada", "pw".toCharArray())
        val events = mutableListOf<String>()
        val handler = ChangePasswordSubmitHandler(
            changerOf(built.authService)!!,
            finish = { events += "finish" },
            main = InlineMain(),
            background = InlineBackground(),
        )
        handler.control = RootControl(events)
        handler.submit("pw".toCharArray(), "new-password".toCharArray())

        assertEquals(
            "wiring: change password: a held previous key must answer held and never run the finish",
            listOf("held"),
            events,
        )
    }

    @Test
    fun `a wrong current password answers wrong current and never runs the finish`() {
        val built = root(answeringChange(keysSettlingHttp(loginHttp, 3), 401, ByteArray(0)))
        built.authService.login("ada", "pw".toCharArray())
        val events = mutableListOf<String>()
        val handler = ChangePasswordSubmitHandler(
            changerOf(built.authService)!!,
            finish = { events += "finish" },
            main = InlineMain(),
            background = InlineBackground(),
        )
        handler.control = RootControl(events)
        handler.submit("wrong-pw".toCharArray(), "new-password".toCharArray())

        assertEquals(
            "wiring: change password: a wrong current password must answer wrong current and never run the finish",
            listOf("wrongCurrent"),
            events,
        )
    }
}
