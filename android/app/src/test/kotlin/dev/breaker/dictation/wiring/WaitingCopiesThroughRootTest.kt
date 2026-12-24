package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.auth.client.WaitingCopiesFailure
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.sync.PullTransportResult
import dev.breaker.dictation.ui.ChangePasswordControl
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The waiting step through the real root: the root's auth service calls it before the change request, a stop
 * sends no change request and shows a sentence, and a lost count reaches the control. The step is set on the
 * root as the app sets it; the converting call of the sync module is a stand-in.
 */
class WaitingCopiesThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val events = mutableListOf<String>()

    /** The agent results that wait on the fake server; a change request deletes them all. */
    private val onServer = mutableListOf("opens", "cannot be saved")
    private var anyway: (() -> Unit)? = null

    /** True when the server does not take the stored session, as after a password change on the website. */
    private var sessionRefused = false
    private var leave: (() -> Unit)? = null

    /** The sign-in transports; the change endpoint is recorded in [events] and answered with a new version. */
    private fun recordingHttp(inner: AuthHttp): AuthHttp =
        AuthHttp { request: AuthHttpRequest ->
            if (request.url.contains("/v1/auth/change-password")) {
                events += "change request"
                onServer.clear()
                AuthHttpReply(200, """{"key_version":4}""".toByteArray())
            } else if (sessionRefused && request.url.contains("/v1/auth/devices")) {
                AuthHttpReply(401, ByteArray(0))
            } else {
                inner.send(request)
            }
        }

    private fun signedInRoot(): BreakerCompositionRoot {
        val http = recordingHttp(keysSettlingHttp(hrLoginHttp(), 3))
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> http },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> http },
            logoutHttp = { _ -> http },
            cryptoService = { HrFakeCrypto() },
        )
            .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        built.authService.login("ada", "pw".toCharArray())
        return built
    }

    private inner class Recorder : ChangePasswordControl {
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

        override fun done(lostResults: Int) {
            events += "done:$lostResults"
        }

        override fun askLostResults(lostResults: Int, anyway: () -> Unit, leave: () -> Unit) {
            events += "ask:$lostResults"
            this@WaitingCopiesThroughRootTest.anyway = anyway
            this@WaitingCopiesThroughRootTest.leave = leave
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

    /** Submits a change through a handler built as the mount builds it, run on the calling thread. */
    private fun submit(built: BreakerCompositionRoot) {
        val server = built.authService as ServerAuthService
        val handler = ChangePasswordSubmitHandler(
            changerOf(server)!!,
            finish = { events += "finish" },
            main = InlineMainPost,
            background = InlineBackground,
            lost = { server.lastLostResults },
        )
        handler.control = Recorder()
        handler.submit("pw".toCharArray(), "new-password".toCharArray())
    }

    private fun assertStopped() {
        assertEquals("app: a stopped change must answer once after the waiting step, events: $events", 2, events.size)
        assertEquals("waiting", events[0])
        assertEquals("app: the control must show the sentence", "failed:${WaitingCopiesFailure().message}", events[1])
    }

    @Test
    fun `a done change runs the waiting step once before the change request`() {
        val built = signedInRoot()
        built.rekey.waiting = { events += "waiting"; 0 }
        submit(built)

        assertEquals(listOf("waiting", "change request", "done", "finish"), events)
    }

    @Test
    fun `a waiting step that says stop sends no change request and shows a sentence`() {
        val built = signedInRoot()
        built.rekey.waiting = { events += "waiting"; null }
        submit(built)

        assertStopped()
    }

    @Test
    fun `a waiting step that stops on a refused session asks for a new sign-in`() {
        val built = signedInRoot()
        sessionRefused = true
        built.rekey.waiting = { events += "waiting"; null }
        submit(built)

        assertEquals("app: trying again later cannot help", listOf("waiting", "signInAgain"), events)
    }

    /** The waiting step over the fake server: it counts the results that can never be saved. */
    private fun countingRoot(): BreakerCompositionRoot {
        val built = signedInRoot()
        built.rekey.waiting = { events += "waiting"; onServer.count { it == "cannot be saved" } }
        return built
    }

    @Test
    fun `a lost result is asked about first and leaving it sends no change request`() {
        submit(countingRoot())
        leave!!()

        assertEquals(listOf("waiting", "ask:1"), events)
        assertEquals(listOf("opens", "cannot be saved"), onServer)
    }

    @Test
    fun `changing anyway with the same number sends the change and tells the loss`() {
        submit(countingRoot())
        anyway!!()

        assertEquals(listOf("waiting", "ask:1", "waiting", "change request", "done:1", "finish"), events)
        assertEquals(emptyList<String>(), onServer)
    }

    @Test
    fun `changing anyway with a grown number asks again and sends nothing`() {
        submit(countingRoot())
        onServer += "cannot be saved"
        anyway!!()

        assertEquals(listOf("waiting", "ask:1", "waiting", "ask:2"), events)
        assertEquals(3, onServer.size)

        anyway!!()

        assertEquals(listOf("change request", "done:2", "finish"), events.takeLast(3))
    }

    @Test
    fun `a list the server does not give stops the change through the wiring`() {
        val built = signedInRoot()
        val refusing = object : HttpTransport {
            override fun send(request: CallRequest): BytesReply = BytesReply(500, ByteArray(0))

            override fun open(request: CallRequest): dev.breaker.dictation.http.StreamReply =
                throw UnsupportedOperationException("open is not used by the waiting step")
        }
        built.rekey.waiting = {
            events += "waiting"
            convertWaitingCopiesWith({ built.credentialVault }, { address }, built.addressedSession, refusing) { pending, _, _ ->
                val listed = pending.fetch()
                if (listed is PullTransportResult.Answered && listed.status == 200) 0 else null
            }
        }
        submit(built)

        assertStopped()
    }
}
