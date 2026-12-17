package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.CompleteResetControl
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The reset answers through the real root: the root's auth service gives the completer, and a submit handler built
 * over that completer and the root's session-live state settles the control. The fake transport answers the
 * complete-reset endpoint with a refusal, or with a login-shaped success; the main post and the background run
 * inline, so the events are recorded in the order the handler made them.
 */
class ResetThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val endpoint = "/v1/auth/complete-reset"
    private val newPassword = "a-very-long-password"
    private val resetCode = "reset-code-value"
    private val loginShaped = """{"token":"tok-reset","role":"user","key_version":0,"account_id":1}"""
    private val refusedLine: String? = AuthFailure(AuthFailureReason.COMPLETE_RESET_REFUSED).message

    /** A main post that runs the block at once. */
    private class RtInlineMain : MainPost {
        override fun post(block: () -> Unit) {
            block()
        }
    }

    /** A background that runs the block at once. */
    private class RtInlineBackground : Background {
        override fun submit(block: () -> Unit) {
            block()
        }
    }

    /** A control that records each answer in order; the done answer records the live state as it is at that moment. */
    private class RtControl(
        private val events: MutableList<String>,
        private val live: SessionLiveState,
    ) : CompleteResetControl {
        override fun refresh() {
            events += "refresh"
        }

        override fun busy() {
            events += "busy"
        }

        override fun done() {
            events += "done live=" + live.liveNow()
        }

        override fun failed(line: String?) {
            events += "failed:$line"
        }
    }

    /** The real root over a transport that answers the complete-reset endpoint with [answer]; the other calls get an empty 200. */
    private fun root(answer: (String) -> AuthHttpReply): BreakerCompositionRoot {
        val auth = HrHttp(answer)
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(auth, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            logoutHttp = { _ -> HrHttp { AuthHttpReply(200, ByteArray(0)) } },
            cryptoService = { HrFakeCrypto() },
        )
        .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    private fun refusing(): BreakerCompositionRoot = root { url ->
        if (url.contains(endpoint)) AuthHttpReply(401, ByteArray(0)) else AuthHttpReply(200, ByteArray(0))
    }

    private fun accepting(): BreakerCompositionRoot = root { url ->
        if (url.contains(endpoint)) AuthHttpReply(200, loginShaped.toByteArray()) else AuthHttpReply(200, ByteArray(0))
    }

    /** One submit through a handler built over the root's own completer and session-live state. */
    private fun submitThrough(
        built: BreakerCompositionRoot,
        events: MutableList<String>,
        code: CharArray,
        replacement: CharArray,
    ) {
        val completer = completerOf(built.authService)
            ?: error("wiring: the root's auth service must give a reset completer")
        val handler = ResetSubmitHandler(completer, built.sessionLive, RtInlineMain(), RtInlineBackground())
        handler.control = RtControl(events, built.sessionLive)
        handler.submit("ada", code, replacement)
    }

    @Test
    fun `the root's auth service gives the reset a completer`() {
        assertNotNull(
            "wiring: the root's auth service must give a reset completer",
            completerOf(refusing().authService),
        )
    }

    @Test
    fun `a refused reset answers failed once with the module's own sentence, never done, and leaves the session not live`() {
        val built = refusing()
        assertFalse("wiring: the session must not be live before the reset", built.sessionLive.liveNow())
        val events = mutableListOf<String>()
        val code = resetCode.toCharArray()
        val replacement = newPassword.toCharArray()
        submitThrough(built, events, code, replacement)
        assertEquals(
            "wiring: a refused reset must answer failed with the sentence AuthFailure gives, and never done",
            listOf("failed:$refusedLine"),
            events,
        )
        assertFalse("wiring: a refused reset must leave the session not live", built.sessionLive.liveNow())
        assertTrue("wiring: the reset code array must be zeroed after a refusal", code.all { it == '\u0000' })
        assertTrue("wiring: the new password array must be zeroed after a refusal", replacement.all { it == '\u0000' })
    }

    @Test
    fun `a done reset answers done only after the session is live`() {
        val built = accepting()
        assertFalse("wiring: the session must not be live before the reset", built.sessionLive.liveNow())
        val events = mutableListOf<String>()
        submitThrough(built, events, resetCode.toCharArray(), newPassword.toCharArray())
        assertEquals(
            "wiring: a done reset must tell the control done while the session is already live",
            listOf("done live=true"),
            events,
        )
        assertTrue("wiring: a done reset must leave the session live", built.sessionLive.liveNow())
    }
}
