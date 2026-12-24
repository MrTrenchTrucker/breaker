package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.ChangePasswordControl
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A too short new password through the real root and the real submit handler: what is sent and what is shown. */
class ChangePasswordTooShortTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val idleHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val accountUrls = mutableListOf<String>()

    private fun root(): BreakerCompositionRoot {
        val inner = keysSettlingHttp(hrLoginHttp(), 3)
        val counting = AuthHttp { request: AuthHttpRequest ->
            accountUrls += request.url
            inner.send(request)
        }
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> counting },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> idleHttp },
            logoutHttp = { _ -> idleHttp },
            cryptoService = { HrFakeCrypto() },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = "https://example.test"))
        return built
    }

    /** A control that records each answer in order into [events]. */
    private class RecordingControl(private val events: MutableList<String>) : ChangePasswordControl {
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

    @Test
    fun `a new password of eleven characters sends nothing and the screen says it is too short`() {
        val built = root()
        built.authService.login("ada", "pw".toCharArray())
        assertNotNull("wiring: change password: the sign-in stored a session", built.authService.currentSession())
        val accountBefore = accountUrls.size
        val otherBefore = idleHttp.sent.size
        val events = mutableListOf<String>()
        var finishes = 0
        val handler = ChangePasswordSubmitHandler(
            changerOf(built.authService)!!,
            finish = { finishes += 1 },
            main = object : MainPost {
                override fun post(block: () -> Unit) {
                    block()
                }
            },
            background = object : Background {
                override fun submit(block: () -> Unit) {
                    block()
                }
            },
        )
        handler.control = RecordingControl(events)
        val current = "pw".toCharArray()
        val replacement = "abcdefghijk".toCharArray()

        handler.submit(current, replacement)

        assertEquals(
            "wiring: change password: a too short new password must answer with its sentence once",
            listOf("failed:The password is too short."),
            events,
        )
        assertEquals("wiring: change password: no account request", accountBefore, accountUrls.size)
        assertEquals("wiring: change password: no other request", otherBefore, idleHttp.sent.size)
        assertEquals("wiring: change password: the finish must not run", 0, finishes)
        assertTrue("wiring: change password: the current array must be zero", current.all { it == '\u0000' })
        assertTrue("wiring: change password: the replacement array must be zero", replacement.all { it == '\u0000' })
    }
}
